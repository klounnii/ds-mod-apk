#!/usr/bin/env python3
"""Учебная «блокировка» для тестов: как провайдер, рвёт соединения, где в первом пакете видно «discord».

Собирает ClientHello целиком (склеивает куски TCP). Если байты «discord» идут подряд - RST,
иначе разбирает имя сайта и соединяет с настоящим сервером.
Использование: dpi.py <порт> <лог> [--drop] [--upstream хост:порт] [--bind адрес]
"""
import argparse, socket, struct, threading

p = argparse.ArgumentParser()
p.add_argument("port", type=int); p.add_argument("log")
p.add_argument("--drop", action="store_true", help="не рвать, а молчать")
p.add_argument("--upstream")
p.add_argument("--bind", default="0.0.0.0")
A = p.parse_args()
lock = threading.Lock()


def note(s):
    with lock, open(A.log, "a") as f:
        f.write(s + "\n")


def recvn(s, n):
    b = b""
    while len(b) < n:
        c = s.recv(n - len(b))
        if not c:
            raise EOFError
        b += c
    return b


def hello(s):
    raw = body = b""
    while len(body) < 4 or len(body) < 4 + int.from_bytes(body[1:4], "big"):
        h = recvn(s, 5)
        if h[0] != 22:
            raise ValueError("not tls")
        d = recvn(s, struct.unpack(">H", h[3:])[0])
        raw += h + d
        body += d
    return raw, body


def sni(b):
    i = 4 + 34
    i += 1 + b[i]
    i += 2 + int.from_bytes(b[i:i + 2], "big")
    i += 1 + b[i]
    i += 2
    while i < len(b):
        t, n = struct.unpack(">HH", b[i:i + 4])
        if t == 0:
            return b[i + 9:i + 4 + n].decode()
        i += 4 + n


def pump(a, b):
    try:
        while d := a.recv(65536):
            b.sendall(d)
    except OSError:
        pass
    for s in (a, b):
        try:
            s.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass


def serve(c):
    try:
        c.settimeout(20)
        raw, body = hello(c)
        name = sni(body)
        if b"discord" in raw:
            note("BLOCK %s" % name)
            if A.drop:
                c.settimeout(None)
                c.recv(1)
            else:
                c.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
            return
        host, port = A.upstream.rsplit(":", 1) if A.upstream else (name, 443)
        u = socket.create_connection((host, int(port)), 10)
        note("PASS %s" % name)
        u.sendall(raw)
        c.settimeout(None); u.settimeout(None)
        threading.Thread(target=pump, args=(c, u), daemon=True).start()
        pump(u, c)
    except Exception as e:
        note("ERR %r" % e)
    finally:
        c.close()


s = socket.create_server((A.bind, A.port), backlog=128)
note("START")
while True:
    threading.Thread(target=serve, args=(s.accept()[0],), daemon=True).start()
