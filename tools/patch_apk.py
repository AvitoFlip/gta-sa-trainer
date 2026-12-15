#!/usr/bin/env python3
"""Usage: patch_apk.py in.apk out.apk libgtatrainer.so"""
import os, shutil, sys, tempfile, zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import patch_libgame

LIB_DIR = "lib/arm64-v8a/"
GAME_LIB = LIB_DIR + "libGame.so"
TRAINER_LIB = LIB_DIR + "libgtatrainer.so"
SIG_SUFFIXES = (".SF", ".RSA", ".DSA", ".EC")


def stored(name, blob):
    zi = zipfile.ZipInfo(name, date_time=(2020, 1, 1, 0, 0, 0))
    zi.compress_type = zipfile.ZIP_STORED
    zi.external_attr = 0o644 << 16
    return zi, blob


def main(src, dst, trainer_path):
    zin = zipfile.ZipFile(src)
    if GAME_LIB not in zin.namelist():
        shutil.copyfile(src, dst)
        print("%s: no libGame.so, copied as is" % os.path.basename(src))
        return 3

    game = zin.read(GAME_LIB)
    if b"libgtatrainer.so" in game:
        print("libGame.so already patched")
        patched = game
    else:
        with tempfile.TemporaryDirectory() as td:
            a, b = os.path.join(td, "in.so"), os.path.join(td, "out.so")
            open(a, "wb").write(game)
            patch_libgame.main(a, b)
            patched = open(b, "rb").read()
    trainer = open(trainer_path, "rb").read()

    with zipfile.ZipFile(dst, "w") as zout:
        for info in zin.infolist():
            n = info.filename
            if n.startswith("META-INF/") and (n.endswith(SIG_SUFFIXES) or n == "META-INF/MANIFEST.MF"):
                continue
            if n in (GAME_LIB, TRAINER_LIB):
                continue
            zi = zipfile.ZipInfo(n, date_time=info.date_time)
            zi.compress_type = info.compress_type
            zi.external_attr = info.external_attr
            zout.writestr(zi, zin.read(n))
        for name, blob in ((GAME_LIB, patched), (TRAINER_LIB, trainer)):
            zi, data = stored(name, blob)
            zout.writestr(zi, data)
    print("%s: patched -> %s" % (os.path.basename(src), dst))
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    sys.exit(main(*sys.argv[1:]))
