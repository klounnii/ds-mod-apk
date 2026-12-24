package com.dcr.core;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Подключение к Discord без VPN. Провайдер узнаёт Discord по имени сайта в первом пакете TLS
 * (ClientHello). Туннель слушает 127.0.0.1, принимает HTTP CONNECT от сетевого стека Discord и
 * отправляет этот первый пакет частями, разрезав имя. Дальше байты идут без изменений: шифрование
 * остаётся между Discord и его сервером. Туннель пускает только на адреса Discord.
 *
 * Пробуем способы по очереди и запоминаем сработавший. Класс без зависимостей от Android.
 */
public class DcrTunnel {
    public static final int RECORDS = 0;      // два TLS-фрагмента, имя разрезано между ними
    public static final int RECORDS_TTL = 1;  // то же, но первый кусок сначала не доходит и идёт повторно
    public static final int SEGMENTS = 2;     // обычный пакет двумя кусками TCP
    public static final int PLAIN = 3;        // как есть
    static final int MODES = 4;
    private static final String[] NAMES = {"фрагменты TLS", "фрагменты TLS + повтор", "куски TCP", "без изменений"};

    private static final String[] DOMAINS = {
            "discord.com", "discord.gg", "discordapp.com", "discordapp.net", "discord.media",
            "discord.dev", "discord.gift", "discord.new", "discordstatus.com", "dis.gd"};

    private static final int MAX_HEAD = 8192;
    private static final int MAX_ADDRESSES = 3;

    protected int connectTimeoutMs = 4000;
    protected int answerTimeoutMs = 3000;

    private final AtomicInteger seq = new AtomicInteger();
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "dcr-net-" + seq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    private ServerSocket server;
    private volatile int good = RECORDS;
    private volatile int lastLogged = -1;
    private final int[] wins = new int[MODES];
    private int opened, failed;
    private String lastError;
    private final java.util.Set<String> loggedErrors = new java.util.HashSet<>();

    /* ---- точки расширения: Android-часть и тесты ---- */

    /** Меняет TTL исходящих пакетов; false - не поддерживается. */
    protected boolean setTtl(Socket s, int ttl) { return false; }
    protected void log(String msg) { }
    protected InetAddress[] resolve(String host) throws IOException { return InetAddress.getAllByName(host); }
    protected int remotePort(int port) { return port; }

    /* ---- публичная часть ---- */

    public static boolean isDiscordHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        for (String d : DOMAINS) {
            if (h.equals(d) || h.endsWith("." + d)) return true;
        }
        return false;
    }

    /** Запускает туннель (повторный вызов ничего не делает) и возвращает порт на 127.0.0.1. */
    public synchronized int start() throws IOException {
        if (server != null && !server.isClosed()) return server.getLocalPort();
        final ServerSocket ss = new ServerSocket();
        ss.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0), 64);
        server = ss;
        pool.execute(() -> acceptLoop(ss));
        return ss.getLocalPort();
    }

    public synchronized boolean isRunning() {
        return server != null && !server.isClosed();
    }

    public String diagnostics() {
        synchronized (wins) {
            StringBuilder sb = new StringBuilder();
            sb.append("соединений ").append(opened).append(" · не вышло ").append(failed);
            for (int i = 0; i < MODES; i++) {
                if (wins[i] > 0) sb.append("\n  ").append(NAMES[i]).append(": ").append(wins[i]);
            }
            if (lastError != null) sb.append("\n  последняя ошибка: ").append(lastError);
            return sb.toString();
        }
    }

    /* ---- приём ---- */

    private void acceptLoop(ServerSocket ss) {
        while (!ss.isClosed()) {
            final Socket c;
            try {
                c = ss.accept();
            } catch (IOException e) {
                if (ss.isClosed()) return;
                try {
                    Thread.sleep(200);   // например, кончились дескрипторы
                } catch (InterruptedException ie) {
                    return;
                }
                continue;
            }
            try {
                pool.execute(() -> serve(c));
            } catch (Throwable t) {
                close(c);
            }
        }
    }

    private void serve(Socket client) {
        Socket up = null;
        try {
            client.setTcpNoDelay(true);
            client.setSoTimeout(15000);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            String target = readConnect(in);
            int colon = target == null ? -1 : target.lastIndexOf(':');
            String host = colon > 0 ? target.substring(0, colon) : null;
            if (!isDiscordHost(host) || !"443".equals(target.substring(colon + 1))) {
                out.write("HTTP/1.1 403 Forbidden\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                return;
            }
            out.write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
            byte[] hello = readRecord(in);
            Answer a = open(host, hello);
            up = a.socket;
            out.write(a.first, 0, a.length);
            out.flush();
            client.setSoTimeout(0);
            relay(client, up);
        } catch (Throwable ignored) {
            // соединение закроется, и Discord сам попробует напрямую
        } finally {
            close(client);
            close(up);
        }
    }

    /** Читает запрос CONNECT и возвращает «хост:порт» (null - это не CONNECT). */
    private static String readConnect(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 4 || !sb.substring(sb.length() - 4).equals("\r\n\r\n")) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            if (sb.length() >= MAX_HEAD) throw new IOException("head too long");
            sb.append((char) b);
        }
        String[] p = sb.substring(0, sb.indexOf("\r\n")).split(" ");
        return p.length >= 2 && p[0].equals("CONNECT") ? p[1] : null;
    }

    private static byte[] readRecord(InputStream in) throws IOException {
        byte[] h = new byte[5];
        readFully(in, h, 0, 5);
        int len = ((h[3] & 0xff) << 8) | (h[4] & 0xff);
        byte[] r = new byte[5 + len];
        System.arraycopy(h, 0, r, 0, 5);
        readFully(in, r, 5, len);
        return r;
    }

    private static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int n = in.read(b, off, len);
            if (n < 0) throw new EOFException();
            off += n;
            len -= n;
        }
    }

    /* ---- подключение к серверу ---- */

    private static final class Answer {
        Socket socket;
        byte[] first;
        int length;
    }

    private Answer open(String host, byte[] hello) throws IOException {
        IOException err = null;
        int from = good;
        InetAddress[] all = resolveSorted(host);
        for (int i = 0; i < MODES; i++) {
            int mode = (from + i) % MODES;
            Socket s = null;
            try {
                s = connect(all);
                if (!sendHello(s, hello, host, mode)) {
                    close(s);
                    continue;
                }
                s.setSoTimeout(answerTimeoutMs);
                byte[] buf = new byte[16384];
                int n = s.getInputStream().read(buf);
                // 0x16 - сервер ответил на рукопожатие; всё остальное - обрыв, заглушка или отказ
                if (n <= 0 || buf[0] != 0x16) throw new IOException(n <= 0 ? "обрыв" : "чужой ответ");
                s.setSoTimeout(0);
                won(host, mode);
                Answer a = new Answer();
                a.socket = s;
                a.first = buf;
                a.length = n;
                return a;
            } catch (ConnectFailed e) {
                lost(host, e);
                throw e;   // адрес недоступен целиком - способ отправки не поможет
            } catch (IOException e) {
                close(s);
                err = e;
            }
        }
        lost(host, err);
        throw err != null ? err : new IOException("no mode");
    }

    private static final class ConnectFailed extends IOException {
        ConnectFailed(Throwable cause) {
            super(cause instanceof java.net.SocketTimeoutException ? "сервер не отвечает"
                    : cause instanceof java.net.ConnectException ? "сервер отказал в соединении" : "нет связи: " + cause);
        }
    }

    private InetAddress[] resolveSorted(String host) throws IOException {
        InetAddress[] a;
        try {
            a = resolve(host);
        } catch (IOException e) {
            lost(host, new IOException("адрес не найден (DNS)"));
            throw e;
        }
        List<InetAddress> r = new ArrayList<>();
        for (InetAddress x : a) if (x instanceof Inet4Address) r.add(x);
        for (InetAddress x : a) if (!(x instanceof Inet4Address)) r.add(x);
        return r.toArray(new InetAddress[0]);
    }

    private Socket connect(InetAddress[] all) throws ConnectFailed {
        Throwable err = null;
        for (int i = 0; i < Math.min(MAX_ADDRESSES, all.length); i++) {
            Socket s = new Socket();
            try {
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress(all[i], remotePort(443)), connectTimeoutMs);
                return s;
            } catch (IOException e) {
                close(s);
                err = e;
            }
        }
        throw new ConnectFailed(err);
    }

    private boolean sendHello(Socket s, byte[] hello, String host, int mode) throws IOException {
        OutputStream out = s.getOutputStream();
        int cut = cutPoint(hello, host);
        if (mode == PLAIN || cut <= 5) {
            out.write(hello);
            out.flush();
            return true;
        }
        byte[] a, b;
        if (mode == SEGMENTS) {
            a = slice(hello, 0, cut);
            b = slice(hello, cut, hello.length);
        } else {
            a = record(hello, 5, cut);
            b = record(hello, cut, hello.length);
        }
        boolean ttl = mode == RECORDS_TTL;
        if (ttl && !setTtl(s, 1)) return false;
        out.write(a);
        out.flush();
        pause(ttl ? 5 : 20);   // чтобы куски ушли разными пакетами
        if (ttl && !setTtl(s, 64)) return false;
        out.write(b);
        out.flush();
        return true;
    }

    /** Место внутри имени сайта («dis|cord»), где режем пакет; 0 - имени в пакете нет. */
    static int cutPoint(byte[] hello, String host) {
        byte[] h = host.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 5; i + h.length <= hello.length; i++) {
            for (int j = 0; j < h.length; j++) {
                if (hello[i + j] != h[j]) continue outer;
            }
            return i + Math.max(0, host.indexOf("dis")) + 3;
        }
        return 0;
    }

    private static byte[] slice(byte[] b, int from, int to) {
        byte[] r = new byte[to - from];
        System.arraycopy(b, from, r, 0, r.length);
        return r;
    }

    /** Отдельная запись TLS с частью исходной. */
    private static byte[] record(byte[] hello, int from, int to) {
        byte[] r = new byte[5 + to - from];
        System.arraycopy(hello, 0, r, 0, 3);
        r[3] = (byte) ((to - from) >> 8);
        r[4] = (byte) (to - from);
        System.arraycopy(hello, from, r, 5, to - from);
        return r;
    }

    private void won(String host, int mode) {
        good = mode;
        synchronized (wins) {
            opened++;
            wins[mode]++;
        }
        if (lastLogged != mode) {
            lastLogged = mode;
            log("сеть: " + host + " открылся (" + NAMES[mode] + ")");
        }
    }

    private void lost(String host, IOException e) {
        String m = host + ": " + (e == null ? "?" : e.getMessage());
        boolean fresh;
        synchronized (wins) {
            failed++;
            fresh = loggedErrors.size() < 30 && loggedErrors.add(m);
            lastError = m;
        }
        if (fresh) log("сеть: " + m);
    }

    /* ---- пересылка ---- */

    private void relay(final Socket client, final Socket up) throws IOException {
        pool.execute(() -> pump(client, up));
        pump(up, client);
    }

    private static void pump(Socket from, Socket to) {
        byte[] buf = new byte[32768];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        } catch (Throwable ignored) {
            // обрыв с любой стороны закрывает обе
        } finally {
            close(from);
            close(to);
        }
    }

    private static void pause(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void close(Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
            // уже закрыт
        }
    }
}
