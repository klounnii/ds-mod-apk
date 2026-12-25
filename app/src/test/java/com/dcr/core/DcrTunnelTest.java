package com.dcr.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class DcrTunnelTest {
    @Test
    public void onlyDiscordHosts() {
        assertTrue(DcrTunnel.isDiscordHost("discord.com"));
        assertTrue(DcrTunnel.isDiscordHost("CDN.discordapp.com"));
        assertTrue(DcrTunnel.isDiscordHost("gateway-us-east1-b.discord.gg"));
        assertFalse(DcrTunnel.isDiscordHost("notdiscord.com"));
        assertFalse(DcrTunnel.isDiscordHost("discord.com.evil.org"));
        assertFalse(DcrTunnel.isDiscordHost(null));
    }

    /** Имя сайта не видно подряд, но сервер, склеив записи TLS, получает исходный пакет. */
    @Test
    public void splitsNameAndKeepsBytes() throws Exception {
        final String host = "cdn.discordapp.com";
        byte[] body = ("....." + host + "tail").getBytes(StandardCharsets.US_ASCII);
        byte[] hello = new byte[5 + body.length];
        hello[0] = 0x16; hello[1] = 3; hello[2] = 1; hello[4] = (byte) body.length;
        System.arraycopy(body, 0, hello, 5, body.length);

        try (ServerSocket srv = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            DcrTunnel t = new DcrTunnel() {
                @Override protected InetAddress[] resolve(String h) {
                    return new InetAddress[]{InetAddress.getLoopbackAddress()};
                }
                @Override protected int remotePort(int p) { return srv.getLocalPort(); }
            };
            try (Socket c = new Socket(InetAddress.getLoopbackAddress(), t.start())) {
                c.setSoTimeout(5000);
                c.getOutputStream().write(("CONNECT " + host + ":443 HTTP/1.1\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                DataInputStream in = new DataInputStream(c.getInputStream());
                byte[] ok = new byte["HTTP/1.1 200 OK\r\n\r\n".length()];
                in.readFully(ok);
                assertTrue(new String(ok, StandardCharsets.US_ASCII).startsWith("HTTP/1.1 200"));
                c.getOutputStream().write(hello);

                srv.setSoTimeout(5000);
                try (Socket s = srv.accept()) {
                    DataInputStream si = new DataInputStream(s.getInputStream());
                    ByteArrayOutputStream joined = new ByteArrayOutputStream(), raw = new ByteArrayOutputStream();
                    while (joined.size() < body.length) {
                        byte[] h = new byte[5];
                        si.readFully(h);
                        byte[] d = new byte[((h[3] & 0xff) << 8) | (h[4] & 0xff)];
                        si.readFully(d);
                        raw.write(h); raw.write(d); joined.write(d);
                    }
                    assertArrayEquals(body, joined.toByteArray());
                    assertFalse(new String(raw.toByteArray(), StandardCharsets.ISO_8859_1).contains("discord"));
                    s.getOutputStream().write(new byte[]{0x16, 1, 2});
                    byte[] back = new byte[3];
                    in.readFully(back);
                    assertEquals(0x16, back[0]);
                }
            }
        }
    }

    /** Большая отправка (аватарка, файл) при медленном сервере доходит целиком, и ответ возвращается. */
    @Test
    public void bigUploadSurvives() throws Exception {
        final byte[] body = "....discord.com".getBytes(StandardCharsets.US_ASCII);
        final byte[] big = new byte[8 * 1024 * 1024];
        new java.util.Random(7).nextBytes(big);
        try (ServerSocket srv = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            DcrTunnel t = new DcrTunnel() {
                @Override protected InetAddress[] resolve(String h) {
                    return new InetAddress[]{InetAddress.getLoopbackAddress()};
                }
                @Override protected int remotePort(int p) { return srv.getLocalPort(); }
            };
            srv.setSoTimeout(5000);
            final byte[] got = new byte[big.length];
            final Throwable[] fail = {null};
            Thread server = new Thread(() -> {
                try (Socket s = srv.accept()) {
                    s.setSoTimeout(10000);
                    DataInputStream si = new DataInputStream(s.getInputStream());
                    for (int n = 0; n < body.length; ) {
                        byte[] h = new byte[5];
                        si.readFully(h);
                        byte[] d = new byte[((h[3] & 0xff) << 8) | (h[4] & 0xff)];
                        si.readFully(d);
                        n += d.length;
                    }
                    s.getOutputStream().write(new byte[]{0x16, 1, 2});
                    for (int off = 0; off < got.length; off += 1024 * 1024) {
                        Thread.sleep(100);
                        si.readFully(got, off, 1024 * 1024);
                    }
                    s.getOutputStream().write("done".getBytes(StandardCharsets.US_ASCII));
                } catch (Throwable e) {
                    fail[0] = e;
                }
            });
            server.start();
            try (Socket c = new Socket(InetAddress.getLoopbackAddress(), t.start())) {
                c.setSoTimeout(10000);
                c.getOutputStream().write("CONNECT discord.com:443 HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                DataInputStream in = new DataInputStream(c.getInputStream());
                in.readFully(new byte["HTTP/1.1 200 OK\r\n\r\n".length()]);
                byte[] hello = new byte[5 + body.length];
                hello[0] = 0x16; hello[1] = 3; hello[2] = 1; hello[4] = (byte) body.length;
                System.arraycopy(body, 0, hello, 5, body.length);
                c.getOutputStream().write(hello);
                in.readFully(new byte[3]);
                c.getOutputStream().write(big);
                byte[] done = new byte[4];
                in.readFully(done);
                assertEquals("done", new String(done, StandardCharsets.US_ASCII));
            }
            server.join(5000);
            if (fail[0] != null) throw new AssertionError(fail[0]);
            assertArrayEquals(big, got);
        }
    }
}
