"""Check APK zip alignment, APK and AAB ELF load segments, and the AAB signature."""

import os
import struct
import subprocess
import sys
import zipfile
from pathlib import Path


def check_elf(data: bytes, name: str):
    if data[:4] != b"\x7fELF" or data[4] not in (1, 2) or data[5] != 1:
        raise ValueError(f"Unknown ELF format in {name}")
    wide = data[4] == 2
    offset = struct.unpack_from("<Q" if wide else "<I", data, 32 if wide else 28)[0]
    stride, count = struct.unpack_from("<HH", data, 54 if wide else 42)
    found = False
    for index in range(count):
        pos = offset + index * stride
        if struct.unpack_from("<I", data, pos)[0] != 1:  # PT_LOAD
            continue
        found = True
        if wide:
            start, address = struct.unpack_from("<QQ", data, pos + 8)
            align = struct.unpack_from("<Q", data, pos + 48)[0]
        else:
            start, address = struct.unpack_from("<II", data, pos + 4)
            align = struct.unpack_from("<I", data, pos + 28)[0]
        if align < 16384 or (start - address) % 16384:
            raise ValueError(f"Unaligned ELF load segment in {name}")
    if not found:
        raise ValueError(f"No load segments in {name}")


def check(archive: Path):
    if archive.suffix == ".apk":
        sdk = Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
        build_tools = sdk / "build-tools" / "37.0.0"
        subprocess.run([build_tools / "zipalign", "-c", "-P", "16", "4", archive], check=True)
        subprocess.run([build_tools / "apksigner", "verify", archive], check=True)
    elif archive.suffix == ".aab":
        result = subprocess.run(["jarsigner", "-J-Duser.language=en", "-verify", archive],
                                check=True, text=True, capture_output=True)
        if "jar verified." not in result.stdout or "unsigned entries" in result.stdout:
            raise ValueError(f"Missing or incomplete AAB signature on {archive}")
    else:
        raise ValueError(f"Expected .apk or .aab file, got {archive}")

    with zipfile.ZipFile(archive) as package:
        libs = [n for n in package.namelist() if n.endswith(".so")]
        for entry in libs:
            # Compose's graphics-path runtime loads this JNI library even on API 34+.
            if Path(entry).name != "libandroidx.graphics.path.so":
                raise ValueError(f"Unexpected native dependency: {entry}")
            check_elf(package.read(entry), entry)
        print(f"{archive}: signature and 16 KB checks passed ({len(libs)} native files)")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Pass at least one APK or AAB")
    for filename in sys.argv[1:]:
        check(Path(filename))
