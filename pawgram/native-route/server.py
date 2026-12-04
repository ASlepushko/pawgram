import asyncio
import hashlib
import re
import ipaddress
import os
import sqlite3
import ssl
import struct
from collections import Counter
from pathlib import Path

NETWORKS = tuple(map(ipaddress.ip_network, (
    "149.154.160.0/20", "91.108.4.0/22", "91.108.8.0/22", "91.108.12.0/22",
    "91.108.16.0/22", "91.108.20.0/22", "91.108.56.0/22", "185.76.151.0/24",
    "2001:b28:f23c::/47", "2001:b28:f23f::/48", "2001:67c:4e8::/48",
)))
ALLOWED_PORTS = {80, 443, 5222}
REPLY = b"\x05%s\x00\x01\x00\x00\x00\x00\x00\x00"
LIMIT = 64
PER_KEY_LIMIT = 12
active = 0
active_by_key = Counter()


class RouteKeys:
    def __init__(self, path, database=None):
        self.path = path
        self.database = database
        self.snapshot = None
        self.hashes = frozenset()

    def allows(self, digest):
        try:
            with self.path.open("rb") as credentials:
                metadata = os.fstat(credentials.fileno())
                snapshot = (metadata.st_dev, metadata.st_ino, metadata.st_mtime_ns, metadata.st_size)
                if snapshot != self.snapshot:
                    self.hashes = frozenset(
                        value for line in credentials
                        if re.fullmatch(rb"[0-9a-f]{64}", value := line.partition(b"#")[0].strip())
                    )
                    self.snapshot = snapshot
        except OSError:
            self.snapshot = None
            self.hashes = frozenset()
        if digest in self.hashes:
            return True
        if not self.database:
            return False
        try:
            conn = sqlite3.connect(Path(self.database).as_uri() + "?mode=ro", uri=True, timeout=0.1)
            try:
                return conn.execute(
                    "SELECT 1 FROM requests WHERE digest=? AND state='approved'",
                    (digest.decode("ascii"),),
                ).fetchone() is not None
            finally:
                conn.close()
        except sqlite3.Error:
            return False


async def wait_for_revocation(keys, digest):
    while keys.allows(digest):
        await asyncio.sleep(5)


async def send(writer, data):
    writer.write(data)
    await writer.drain()


async def receive_user(reader):
    size = (await reader.readexactly(1))[0]
    return await reader.readexactly(size)


async def negotiate(reader, writer, keys):
    version, count = await reader.readexactly(2)
    methods = await reader.readexactly(count)
    if version != 5 or 2 not in methods:
        await send(writer, b"\x05\xff")
        return
    await send(writer, b"\x05\x02")
    version = (await reader.readexactly(1))[0]
    user = await receive_user(reader)
    password = await receive_user(reader)
    digest = hashlib.sha256(password).hexdigest().encode("ascii")
    if (version != 1 or user != b"pawgram" or not re.fullmatch(rb"[0-9a-f]{64}", password)
            or not keys.allows(digest) or active_by_key[digest] >= PER_KEY_LIMIT):
        await send(writer, b"\x01\x01")
        return
    await send(writer, b"\x01\x00")
    version, command, reserved, family = await reader.readexactly(4)
    if (version, command, reserved) != (5, 1, 0) or family not in (1, 4):
        await send(writer, REPLY % b"\x07")
        return
    ip = ipaddress.ip_address(await reader.readexactly(4 if family == 1 else 16))
    port, = struct.unpack("!H", await reader.readexactly(2))
    if port not in ALLOWED_PORTS or not any(ip in network for network in NETWORKS):
        await send(writer, REPLY % b"\x02")
        return
    if not keys.allows(digest) or active_by_key[digest] >= PER_KEY_LIMIT:
        await send(writer, REPLY % b"\x02")
        return
    active_by_key[digest] += 1
    return digest, str(ip), port


async def pump(reader, writer):
    while data := await asyncio.wait_for(reader.read(65536), 900):
        await send(writer, data)


async def forward(reader, writer, keys):
    global active
    if active >= LIMIT:
        writer.close()
        return
    active += 1
    upstream = None
    digest = None
    try:
        async with asyncio.timeout(10):
            target = await negotiate(reader, writer, keys)
            if target is None:
                return
            digest, address, port = target
            try:
                remote, upstream = await asyncio.open_connection(address, port)
            except OSError:
                await send(writer, REPLY % b"\x05")
                return
            print("Telegram TCP connection established", flush=True)
            await send(writer, REPLY % b"\x00")
        streams = {asyncio.create_task(pump(reader, upstream)),
                   asyncio.create_task(pump(remote, writer)),
                   asyncio.create_task(wait_for_revocation(keys, digest))}
        try:
            await asyncio.wait(streams, return_when=asyncio.FIRST_COMPLETED)
        finally:
            for stream in streams:
                stream.cancel()
            await asyncio.gather(*streams, return_exceptions=True)
    except (TimeoutError, OSError, asyncio.IncompleteReadError):
        pass
    finally:
        if upstream is not None:
            upstream.close()
        writer.close()
        active -= 1
        if digest is not None:
            active_by_key[digest] -= 1
            if not active_by_key[digest]:
                del active_by_key[digest]


async def main():
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.minimum_version = ssl.TLSVersion.TLSv1_2
    tls.load_cert_chain("server.pem", "server.key")
    registry = Path(os.environ["PAWGRAM_ROUTE_KEYS"])
    with registry.open("rb"):
        pass
    keys = RouteKeys(registry, os.environ.get("PAWGRAM_ENROLLMENT_DB"))
    server = await asyncio.start_server(
        lambda reader, writer: forward(reader, writer, keys),
        "10.8.0.3", 19443, ssl=tls, ssl_handshake_timeout=8,
    )
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
