"""Move one named manual key into the approval database without changing the device key."""
import argparse
import sqlite3
import time
from contextlib import closing
from pathlib import Path

from manage_keys import update_registry


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("registry", type=Path)
    parser.add_argument("database", type=Path)
    parser.add_argument("name")
    parser.add_argument("device_label")
    args = parser.parse_args()

    def migrate(digest):
        with closing(sqlite3.connect(args.database, timeout=3)) as db, db:
            existing = db.execute("SELECT state, label FROM requests WHERE digest=?", (digest,)).fetchone()
            if existing is not None:
                if existing != ("approved", args.device_label):
                    raise ValueError("This credential already has a different enrollment state")
                return
            db.execute("""INSERT INTO requests (digest, phone, created, state, label)
                VALUES (?, '', ?, 'approved', ?)""", (digest, int(time.time()), args.device_label))

    update_registry(args.registry, "revoke", args.name, before_remove=migrate)


if __name__ == "__main__":
    main()
