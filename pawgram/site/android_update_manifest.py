"""Produce the public OTA manifest after the signed Android release has been built."""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt", required=True)
    parser.add_argument("--apksigner", required=True)
    args = parser.parse_args()
    subprocess.run([args.apksigner, "verify", str(args.apk)], check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    metadata = subprocess.check_output([args.aapt, "dump", "badging", str(args.apk)], text=True)
    package = re.search(
        r"^package: name='dev\.pawgram\.telegram' versionCode='([0-9]+)' versionName='([0-9A-Za-z.\-]+)'",
        metadata, re.MULTILINE,
    )
    if not package or "application-debuggable" in metadata or "native-code: 'arm64-v8a'" not in metadata:
        parser.error("Expected a signed Pawgram ARM64 release APK")
    version, name = package.groups()
    filename = f"pawgram-{name}-{version}-arm64-release.apk"
    if args.apk.name != filename:
        parser.error(f"APK must be named {filename}")
    with args.apk.open("rb") as stream:
        checksum = hashlib.sha256()
        for data in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(data)
    print(json.dumps({
        "versionName": name, "versionCode": int(version), "size": args.apk.stat().st_size,
        "sha256": checksum.hexdigest(), "file": filename,
    }))


if __name__ == "__main__":
    main()
