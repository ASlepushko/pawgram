"""Issue and revoke Pawgram relay keys in the SHA-256 registry."""
import argparse
import fcntl
import hashlib
import os
import re
import secrets
import tempfile
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("registry", type=Path)
    parser.add_argument("action", choices=("issue", "revoke"))
    parser.add_argument("name")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,64}", args.name):
        parser.error("Name must contain 1–64 letters, digits, dots, underscores or hyphens")

    registry = args.registry
    os.umask(0o077)
    with registry.with_name(registry.name + ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        entries = registry.read_text().splitlines() if registry.exists() else []
        suffix = f" # {args.name}"
        remaining = [entry for entry in entries if not entry.endswith(suffix)]
        key = None
        if args.action == "issue":
            if remaining != entries:
                parser.error("Name already has a key. Revoke it before issuing another.")
            key = secrets.token_hex(32)
            digest = hashlib.sha256(key.encode("ascii")).hexdigest()
            remaining.append(digest + suffix)
        elif remaining == entries:
            parser.error("No key found for this name.")

        with tempfile.NamedTemporaryFile(mode="w", dir=registry.parent, delete=False) as output:
            temporary = Path(output.name)
            try:
                output.writelines(entry + "\n" for entry in remaining)
                output.flush()
                os.fsync(output.fileno())
                os.replace(temporary, registry)
            finally:
                temporary.unlink(missing_ok=True)

    if key is not None:
        print(key)


if __name__ == "__main__":
    main()
