#!/usr/bin/env python3
"""Create a separate application file for the Wave 7.2.21 v4 renderer only."""

import hashlib
import sys
from pathlib import Path

V4 = "a73d2acfe627734e61b41deabfaf0af22080ec715101a502e60e7e2542fd9747"


def patch(data):
    if hashlib.sha256(data).hexdigest() != V4:
        raise ValueError("Not this Wave v4 application")
    buf = bytearray(data)
    for name, offset, limit in [
        ("seek", 0x132104 - 0x8000, 92),
        ("select", 0x141B30 - 0x8000, 40),
    ]:
        part = Path(__file__).with_name(name + ".bin").read_bytes()
        if not 0 < len(part) <= limit:
            raise ValueError("Invalid component")
        buf[offset : offset + len(part)] = part
    return bytes(buf)


if __name__ == "__main__":
    new = patch(Path(sys.argv[1]).read_bytes())
    with open(sys.argv[2], "xb") as out:
        out.write(new)
    print(hashlib.sha256(new).hexdigest())
