#!/usr/bin/env python3
"""Check Android shared library ABI and page alignment, including inside an APK."""
import argparse
import struct
import zipfile
from pathlib import Path

ABIS = {"x86": (1, 3), "armeabi-v7a": (1, 40), "arm64-v8a": (2, 183), "x86_64": (2, 62)}

def check(data, abi):
    bits, machine = ABIS[abi]
    if data[:6] != b"\x7fELF" + bytes((bits, 1)) or struct.unpack_from("<HH", data, 16) != (3, machine):
        raise ValueError(f"Not an Android {abi} ELF shared library")
    if bits == 2:
        phoff = struct.unpack_from("<Q", data, 32)[0]
        entsize, count = struct.unpack_from("<HH", data, 54)
        segments = [struct.unpack_from("<IIQQQQQQ", data, phoff + n * entsize) for n in range(count)]
        loads = [p for p in segments if p[0] == 1]
        if not loads or any(p[7] < 16384 or (p[2] - p[3]) % 16384 for p in loads):
            raise ValueError(f"{abi} ELF is not compatible with 16 KiB pages")

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("file", type=Path)
    parser.add_argument("abis", nargs="+", choices=ABIS)
    args = parser.parse_args()
    if args.file.suffix == ".apk":
        with zipfile.ZipFile(args.file) as apk:
            actual = {n for n in apk.namelist() if n.startswith("lib/") and n.endswith(".so")}
            expected = {f"lib/{abi}/libpalmcore.so" for abi in args.abis}
            if actual != expected:
                raise ValueError(f"Unexpected APK libraries: {actual}; expected {expected}")
            for abi in args.abis:
                check(apk.read(f"lib/{abi}/libpalmcore.so"), abi)
    else:
        if len(args.abis) != 1:
            parser.error("A single library requires one ABI")
        check(args.file.read_bytes(), args.abis[0])
    print(f"Verified native ABI(s): {', '.join(args.abis)}")

if __name__ == "__main__":
    main()
