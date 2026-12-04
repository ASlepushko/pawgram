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

    try:
        key = update_registry(args.registry, args.action, args.name)
    except ValueError as error:
        parser.error(str(error))
    if key is not None:
        print(key)


def update_registry(registry, action, name, before_remove=None):
    if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,64}", name):
        raise ValueError("Invalid key name")
    os.umask(0o077)
    with registry.with_name(registry.name + ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        entries = registry.read_text().splitlines() if registry.exists() else []
        suffix = f" # {name}"
        matches = [entry for entry in entries if entry.endswith(suffix)]
        remaining = [entry for entry in entries if not entry.endswith(suffix)]
        key = None
        if action == "issue":
            if matches:
                raise ValueError("Name already has a key. Revoke it before issuing another.")
            key = secrets.token_hex(32)
            digest = hashlib.sha256(key.encode("ascii")).hexdigest()
            remaining.append(digest + suffix)
        elif len(matches) != 1:
            raise ValueError("Expected exactly one key for this name.")

        with tempfile.NamedTemporaryFile(mode="w", dir=registry.parent, delete=False) as output:
            temporary = Path(output.name)
            try:
                output.writelines(entry + "\n" for entry in remaining)
                output.flush()
                os.fsync(output.fileno())
                if before_remove is not None:
                    digest = matches[0].removesuffix(suffix)
                    if not re.fullmatch(r"[a-f0-9]{64}", digest):
                        raise ValueError("Invalid registry digest")
                    before_remove(digest)
                os.replace(temporary, registry)
            finally:
                temporary.unlink(missing_ok=True)
    return key


if __name__ == "__main__":
    main()
