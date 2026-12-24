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
}
