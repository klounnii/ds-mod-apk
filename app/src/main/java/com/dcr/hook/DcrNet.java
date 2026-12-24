package com.dcr.hook;

import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;

import com.dcr.core.DcrTunnel;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Направляет соединения Discord в {@link DcrTunnel}. OkHttp спрашивает прокси у ProxySelector:
 * для адресов Discord отвечаем «сначала туннель, потом напрямую», для остальных ничего не меняем.
 */
final class DcrNet {
    private DcrNet() {}

    private static final DcrTunnel tunnel = new DcrTunnel() {
        @Override
        protected boolean setTtl(Socket s, int ttl) {
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.fromSocket(s)) {
                if (s.getInetAddress() instanceof java.net.Inet4Address) {
                    Os.setsockoptInt(fd.getFileDescriptor(), OsConstants.IPPROTO_IP, OsConstants.IP_TTL, ttl);
                } else {
                    Os.setsockoptInt(fd.getFileDescriptor(), OsConstants.IPPROTO_IPV6, OsConstants.IPV6_UNICAST_HOPS, ttl);
                }
                return true;
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        protected void log(String msg) {
            DcrLog.i(msg);
        }
    };

    private static final Selector selector = new Selector();
    private static boolean installed;

    static boolean enabled() { return DcrPrefs.bool("net_tunnel", true); }
    static void setEnabled(boolean v) { DcrPrefs.putBool("net_tunnel", v); }

    /** Вызывать до создания Application: OkHttp берёт ProxySelector один раз, при создании клиента. */
    static synchronized void install() {
        if (installed) return;
        installed = true;
        try {
            tunnel.start();
            selector.base = ProxySelector.getDefault();
            // Android заново ставит свой ProxySelector при смене сети (в том числе вкл/выкл VPN).
            XposedBridge.hookAllMethods(ProxySelector.class, "setDefault", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (p.args[0] == selector) return;
                    selector.base = (ProxySelector) p.args[0];
                    p.args[0] = selector;
                }
            });
            ProxySelector.setDefault(selector);
        } catch (Throwable t) {
            DcrLog.e("net install", t);
        }
    }

    static String diagnostics() {
        if (!enabled()) return "выключено";
        return (ProxySelector.getDefault() == selector ? "включено" : "НЕ ПОДКЛЮЧЕНО") + " · " + tunnel.diagnostics();
    }

    private static final class Selector extends ProxySelector {
        volatile ProxySelector base;

        @Override
        public List<Proxy> select(URI uri) {
            ProxySelector b = base;
            List<Proxy> normal = b != null ? b.select(uri) : null;
            if (normal == null || normal.isEmpty()) normal = Collections.singletonList(Proxy.NO_PROXY);
            try {
                boolean ours = "https".equalsIgnoreCase(uri.getScheme())
                        && (uri.getPort() == -1 || uri.getPort() == 443)
                        && DcrTunnel.isDiscordHost(uri.getHost());
                // свой прокси пользователя важнее
                if (!ours || !enabled() || normal.get(0).type() != Proxy.Type.DIRECT) return normal;
                List<Proxy> r = new ArrayList<>();
                r.add(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(
                        java.net.InetAddress.getByAddress("localhost", new byte[]{127, 0, 0, 1}), tunnel.start())));
                r.addAll(normal);
                return r;
            } catch (Throwable t) {
                return normal;
            }
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException e) {
            ProxySelector b = base;
            if (b != null && !(sa instanceof InetSocketAddress && ((InetSocketAddress) sa).getAddress() != null
                    && ((InetSocketAddress) sa).getAddress().isLoopbackAddress())) {
                b.connectFailed(uri, sa, e);
            }
        }
    }
}
