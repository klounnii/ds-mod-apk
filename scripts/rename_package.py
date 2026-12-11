#!/usr/bin/env python3
"""Переименовывает пакет в бинарном AndroidManifest.xml, чтобы мод ставился РЯДОМ с обычным Discord.

Ресурсы не пересобираются: меняется только манифест (строки дописываются в конец пула).
  - manifest@package -> новый пакет;
  - относительные имена классов (".Foo") -> полные (старый пакет + ".Foo");
  - android:authorities, собственные <permission> и ссылки на них, taskAffinity -> под новый пакет
    (иначе Android откажется ставить вторую копию: конфликт провайдеров / разрешений);
  - подпись приложения (android:label) -> новое имя.

Использование: rename_package.py in.apk out.apk new.package "Название"
(out.apk без подписи и выравнивания: дальше zipalign + apksigner).
"""
import struct
import sys
import zipfile

RES_XML_TYPE = 0x0003
RES_STRING_POOL_TYPE = 0x0001
RES_XML_RESOURCE_MAP_TYPE = 0x0180
RES_XML_START_ELEMENT_TYPE = 0x0102
UTF8_FLAG = 0x100
TYPE_STRING = 0x03

A_LABEL = 0x01010001
A_NAME = 0x01010003
A_PERMISSION = 0x01010006
A_READ_PERMISSION = 0x01010007
A_WRITE_PERMISSION = 0x01010008
A_TASK_AFFINITY = 0x01010012
A_AUTHORITIES = 0x01010018
A_TARGET_ACTIVITY = 0x01010202
A_BACKUP_AGENT = 0x0101027F
CLASS_ATTRS = {A_NAME, A_TARGET_ACTIVITY, A_BACKUP_AGENT}
COMPONENTS = {"application", "activity", "activity-alias", "service", "receiver", "provider", "instrumentation"}


def _decode_len8(b, o):
    n = b[o]
    if n & 0x80:
        return ((n & 0x7F) << 8) | b[o + 1], 2
    return n, 1


def _decode_len16(b, o):
    n = struct.unpack_from("<H", b, o)[0]
    if n & 0x8000:
        n2 = struct.unpack_from("<H", b, o + 2)[0]
        return ((n & 0x7FFF) << 16) | n2, 4
    return n, 2


class StringPool:
    def __init__(self, data, off):
        (self.type, self.hsize, self.size, self.count, self.style_count, self.flags,
         self.strings_start, self.styles_start) = struct.unpack_from("<HHIIIIII", data, off)
        self.utf8 = bool(self.flags & UTF8_FLAG)
        offs = struct.unpack_from("<%dI" % self.count, data, off + self.hsize)
        self.style_offs = struct.unpack_from("<%dI" % self.style_count, data, off + self.hsize + 4 * self.count)
        base = off + self.strings_start
        self.strings = []
        for so in offs:
            p = base + so
            if self.utf8:
                _, k = _decode_len8(data, p)
                blen, k2 = _decode_len8(data, p + k)
                p += k + k2
                self.strings.append(data[p:p + blen].decode("utf-8", "replace"))
            else:
                clen, k = _decode_len16(data, p)
                p += k
                self.strings.append(data[p:p + clen * 2].decode("utf-16-le", "replace"))
        self.styles = b""
        if self.style_count:
            self.styles = data[off + self.styles_start: off + self.size]
        self.end = off + self.size

    def add(self, s):
        self.strings.append(s)
        return len(self.strings) - 1

    @staticmethod
    def _enc_len8(n):
        return bytes([n]) if n < 0x80 else bytes([0x80 | (n >> 8), n & 0xFF])

    @staticmethod
    def _enc_len16(n):
        return struct.pack("<H", n) if n < 0x8000 else struct.pack("<HH", 0x8000 | (n >> 16), n & 0xFFFF)

    def build(self):
        blob = bytearray()
        offs = []
        for s in self.strings:
            offs.append(len(blob))
            if self.utf8:
                e = s.encode("utf-8")
                blob += self._enc_len8(len(s.encode("utf-16-le")) // 2) + self._enc_len8(len(e)) + e + b"\x00"
            else:
                e = s.encode("utf-16-le")
                blob += self._enc_len16(len(e) // 2) + e + b"\x00\x00"
        while len(blob) % 4:
            blob += b"\x00"
        hsize = 28
        strings_start = hsize + 4 * len(self.strings) + 4 * self.style_count
        styles_start = strings_start + len(blob) if self.style_count else 0
        size = strings_start + len(blob) + len(self.styles)
        out = struct.pack("<HHIIIIII", RES_STRING_POOL_TYPE, hsize, size, len(self.strings), self.style_count,
                          self.flags, strings_start, styles_start)
        out += struct.pack("<%dI" % len(offs), *offs)
        out += struct.pack("<%dI" % self.style_count, *self.style_offs)
        return out + bytes(blob) + self.styles


def rename(manifest, new_pkg, label):
    data = bytearray(manifest)
    ftype, fhsize, fsize = struct.unpack_from("<HHI", data, 0)
    assert ftype == RES_XML_TYPE, "не бинарный манифест"
    pool = StringPool(data, fhsize)
    assert pool.type == RES_STRING_POOL_TYPE
    rest = bytearray(data[pool.end:fsize])

    # карта ресурсов: индекс строки -> id атрибута
    res_ids = []
    o = 0
    elements = []  # (offset в rest, имя, [(offset атрибута, ns, name, raw, dtype, data)])
    while o < len(rest):
        ctype, chs, csize = struct.unpack_from("<HHI", rest, o)
        if ctype == RES_XML_RESOURCE_MAP_TYPE:
            n = (csize - chs) // 4
            res_ids = list(struct.unpack_from("<%dI" % n, rest, o + chs))
        elif ctype == RES_XML_START_ELEMENT_TYPE:
            ext = o + chs
            ns, name, astart, asize, acount = struct.unpack_from("<IIHHH", rest, ext)
            attrs = []
            for i in range(acount):
                ao = ext + astart + i * asize
                ans, aname, araw, vsize, res0, dtype, vdata = struct.unpack_from("<IIIHBBI", rest, ao)
                attrs.append((ao, ans, aname, araw, dtype, vdata))
            elements.append((o, pool.strings[name], attrs))
        o += csize

    def rid(name_idx):
        return res_ids[name_idx] if name_idx < len(res_ids) else 0

    def sval(a):
        ao, ans, aname, araw, dtype, vdata = a
        if dtype == TYPE_STRING:
            return pool.strings[vdata]
        if araw != 0xFFFFFFFF:
            return pool.strings[araw]
        return None

    def set_str(a, value):
        idx = pool.add(value)
        ao = a[0]
        struct.pack_into("<I", rest, ao + 8, idx)
        struct.pack_into("<HBBI", rest, ao + 12, 8, 0, TYPE_STRING, idx)

    old_pkg = None
    for off, ename, attrs in elements:
        if ename == "manifest":
            for a in attrs:
                if pool.strings[a[2]] == "package" and rid(a[2]) == 0:
                    old_pkg = sval(a)
                    set_str(a, new_pkg)
    assert old_pkg, "нет manifest@package"

    def moved(v):
        if v == old_pkg:
            return new_pkg
        if v.startswith(old_pkg + "."):
            return new_pkg + v[len(old_pkg):]
        return new_pkg + "." + v

    # свои разрешения — переименовать и запомнить
    perm_map = {}
    for off, ename, attrs in elements:
        if ename in ("permission", "permission-group", "permission-tree"):
            for a in attrs:
                if rid(a[2]) == A_NAME:
                    v = sval(a)
                    if v:
                        perm_map[v] = moved(v)
                        set_str(a, perm_map[v])

    app_label = None
    changed = {"classes": 0, "authorities": 0, "permissions": len(perm_map), "labels": 0}
    for off, ename, attrs in elements:
        for a in attrs:
            r = rid(a[2])
            v = sval(a)
            if r in CLASS_ATTRS and ename in COMPONENTS and v:
                if v.startswith("."):
                    set_str(a, old_pkg + v)
                    changed["classes"] += 1
                elif "." not in v:
                    set_str(a, old_pkg + "." + v)
                    changed["classes"] += 1
            elif r == A_AUTHORITIES and v:
                set_str(a, ";".join(moved(x) for x in v.split(";")))
                changed["authorities"] += 1
            elif r in (A_NAME, A_PERMISSION, A_READ_PERMISSION, A_WRITE_PERMISSION) and v in perm_map \
                    and ename not in ("permission", "permission-group", "permission-tree"):
                set_str(a, perm_map[v])
            elif r == A_TASK_AFFINITY and v and (v == old_pkg or v.startswith(old_pkg + ".")):
                set_str(a, moved(v))
            elif r == A_LABEL and ename == "application":
                app_label = (a[4], a[5])

    if label:
        for off, ename, attrs in elements:
            if ename not in ("application", "activity", "activity-alias"):
                continue
            for a in attrs:
                if rid(a[2]) == A_LABEL and (ename == "application" or (a[4], a[5]) == app_label):
                    set_str(a, label)
                    changed["labels"] += 1

    new_pool = pool.build()
    body = new_pool + bytes(rest)
    out = struct.pack("<HHI", RES_XML_TYPE, fhsize, fhsize + len(body)) + data[8:fhsize] + body
    return bytes(out), old_pkg, changed


def main():
    src, dst, new_pkg = sys.argv[1], sys.argv[2], sys.argv[3]
    label = sys.argv[4] if len(sys.argv) > 4 else None
    with zipfile.ZipFile(src) as zin:
        manifest = zin.read("AndroidManifest.xml")
        out, old, changed = rename(manifest, new_pkg, label)
        print("пакет: %s -> %s; %s" % (old, new_pkg, changed))
        with zipfile.ZipFile(dst, "w") as zout:
            for info in zin.infolist():
                name = info.filename
                if name.startswith("META-INF/") and (name.endswith((".SF", ".RSA", ".DSA", ".EC")) or name == "META-INF/MANIFEST.MF"):
                    continue
                buf = out if name == "AndroidManifest.xml" else zin.read(name)
                ni = zipfile.ZipInfo(name, date_time=info.date_time)
                ni.compress_type = info.compress_type
                ni.external_attr = info.external_attr
                zout.writestr(ni, buf)


if __name__ == "__main__":
    main()
