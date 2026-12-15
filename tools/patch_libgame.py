#!/usr/bin/env python3
"""
Патчит libGame.so (GTA SA 2.11.264, arm64, BuildID 560b4710...), добавляя зависимость
libgtatrainer.so. Игра сама подгрузит трейнер при старте.

Использование:  python3 patch_libgame.py libGame.so libGame_patched.so
Оригинал не меняется. Меняются только 2 места:
  1) DT_SONAME в .dynamic  ->  DT_NEEDED
  2) имя одного неиспользуемого экспортируемого символа перезаписывается строкой
     "libgtatrainer.so" (на него никто не ссылается по имени).
"""
import struct, sys, re

BUILD_ID = bytes.fromhex("560b47107a5a82dbe7d12d8e5acb68e3361c29b4")
NEW_NAME = b"libgtatrainer.so\x00"
VICTIM   = b"_ZN21CTaskSimpleGunControl16ChangeFiringTaskEaP7CEntityP7CVectorS3_\x00"

def main(src, dst):
    d = bytearray(open(src, "rb").read())
    if d[:4] != b"\x7fELF" or d[4] != 2 or struct.unpack_from("<H", d, 0x12)[0] != 183:
        sys.exit("Это не arm64 ELF")
    if BUILD_ID not in d:
        sys.exit("BuildID не совпадает — это другая версия libGame.so, оффсеты трейнера не подойдут")

    phoff, = struct.unpack_from("<Q", d, 0x20); phnum, = struct.unpack_from("<H", d, 0x38)
    loads, dyn = [], None
    for i in range(phnum):
        t, fl, off, va, pa, fs, ms, al = struct.unpack_from("<IIQQQQQQ", d, phoff + i * 56)
        if t == 1: loads.append((va, off, fs))
        if t == 2: dyn = (off, fs)
    def v2o(v):
        for va, off, fs in loads:
            if va <= v < va + fs: return off + v - va
        sys.exit("адрес вне сегментов")

    off, size = dyn
    strtab = soname_idx = None
    for i in range(size // 16):
        tag, val = struct.unpack_from("<qQ", d, off + i * 16)
        if tag == 5: strtab = val
        if tag == 14: soname_idx = i
    if strtab is None or soname_idx is None:
        sys.exit("не найден DT_STRTAB/DT_SONAME")
    sbase = v2o(strtab)

    pos = d.find(VICTIM)
    if pos < 0: sys.exit("не найдено имя-жертва в strtab")
    d[pos:pos + len(NEW_NAME)] = NEW_NAME
    new_val = pos - sbase
    struct.pack_into("<qQ", d, off + soname_idx * 16, 1, new_val)   # DT_NEEDED
    open(dst, "wb").write(d)
    print("OK ->", dst, "(NEEDED libgtatrainer.so, strtab off %#x)" % new_val)

if __name__ == "__main__":
    if len(sys.argv) != 3: sys.exit(__doc__)
    main(*sys.argv[1:])
