"""Result body encoding, 4KB chunking, reassembly (PROTOCOL.md section 3)."""
from __future__ import annotations

import base64
import gzip
import json

from .envelope import DESCRIPTION_BUDGET, CalpipeError, make_event

# Envelope overhead estimate: keys, status, enc, seq, mac (64 hex), JSON syntax.
_OVERHEAD = 256
CHUNK_PAYLOAD = DESCRIPTION_BUDGET - _OVERHEAD


def encode_body(body: bytes) -> tuple[str, str]:
    """Return (enc, encoded_text), choosing the smallest representation."""
    try:
        text = body.decode()
        plain = ("utf8", text)
    except UnicodeDecodeError:
        plain = ("b64", base64.b64encode(body).decode())
    gz = ("gzip+b64", base64.b64encode(gzip.compress(body)).decode())
    return min(plain, gz, key=lambda p: len(p[1]))


def decode_body(enc: str, text: str) -> bytes:
    if enc == "utf8":
        return text.encode()
    if enc == "b64":
        return base64.b64decode(text)
    if enc == "gzip+b64":
        return gzip.decompress(base64.b64decode(text))
    raise CalpipeError(f"unknown enc: {enc!r}")


def make_res_events(req_id: str, body: bytes, secret: bytes, *, seq: int,
                    status: str = "ok") -> list[dict]:
    """Build res event(s) for a result. Used by tests to simulate the phone;
    the phone daemon will share this logic."""
    enc, text = encode_body(body)
    if len(text) <= CHUNK_PAYLOAD:
        env = {"v": 1, "status": status, "enc": enc, "body": text, "seq": seq}
        return [make_event(f"calpipe/1 res {req_id}", env, secret)]
    chunks = [text[i:i + CHUNK_PAYLOAD] for i in range(0, len(text), CHUNK_PAYLOAD)]
    events = []
    for i, chunk in enumerate(chunks, 1):
        env = {"v": 1, "status": status, "enc": enc, "body": chunk,
               "seq": seq, "chunked": True}
        events.append(make_event(f"calpipe/1 res {req_id} {i}/{len(chunks)}", env, secret))
    return events


class Incomplete(CalpipeError):
    def __init__(self, missing: list[int], total: int):
        self.missing = missing
        self.total = total
        super().__init__(f"missing chunks {missing} of {total}")


def reassemble(messages) -> bytes:
    """Reassemble res Messages (already MAC-verified) into the result body."""
    msgs = list(messages)
    if not msgs:
        raise Incomplete([], 0)
    if len(msgs) == 1 and msgs[0].chunk_total is None:
        env = msgs[0].envelope
        return decode_body(env["enc"], env["body"])
    total = msgs[0].chunk_total
    by_seq = {}
    for m in msgs:  # duplicates: first wins, identical by MAC anyway
        if m.chunk_total != total:
            raise CalpipeError("inconsistent chunk totals")
        by_seq.setdefault(m.chunk_seq, m)
    missing = [i for i in range(1, total + 1) if i not in by_seq]
    if missing:
        raise Incomplete(missing, total)
    enc = by_seq[1].envelope["enc"]
    text = "".join(by_seq[i].envelope["body"] for i in range(1, total + 1))
    return decode_body(enc, text)
