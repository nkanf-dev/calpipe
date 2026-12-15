"""Envelope construction, signing, and event parsing (PROTOCOL.md section 1)."""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import re
import secrets
import time
from dataclasses import dataclass, field
from pathlib import Path

TITLE_RE = re.compile(
    r"^calpipe/1 (req|res|ack|hb|cap) ([a-z2-7]{8}|phone)(?: (\d+)/(\d+))?$"
)
DESCRIPTION_BUDGET = 4096  # bytes, PROTOCOL.md section 3


class CalpipeError(Exception):
    pass


class BadMac(CalpipeError):
    pass


class BadEvent(CalpipeError):
    pass


def load_secret() -> bytes:
    env = os.environ.get("CALPIPE_SECRET")
    if env:
        return env.encode()
    path = Path.home() / ".calpipe" / "secret"
    if path.exists():
        return path.read_text().strip().encode()
    raise CalpipeError("no secret: set CALPIPE_SECRET or write ~/.calpipe/secret")


def new_id() -> str:
    return base64.b32encode(secrets.token_bytes(5)).decode().lower()


def canonical(obj: dict) -> bytes:
    return json.dumps(obj, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()


def sign(envelope: dict, secret: bytes) -> dict:
    env = {k: v for k, v in envelope.items() if k != "mac"}
    env["mac"] = hmac.new(secret, canonical(env), hashlib.sha256).hexdigest()
    return env


def verify(envelope: dict, secret: bytes) -> None:
    mac = envelope.get("mac")
    if not mac:
        raise BadMac("unsigned envelope")
    env = {k: v for k, v in envelope.items() if k != "mac"}
    expect = hmac.new(secret, canonical(env), hashlib.sha256).hexdigest()
    if not hmac.compare_digest(mac, expect):
        raise BadMac("mac mismatch")


@dataclass
class Message:
    kind: str
    id: str
    envelope: dict
    chunk_seq: int | None = None
    chunk_total: int | None = None
    event_id: str | None = None  # calendar-side id, for cleanup


def make_event(title: str, envelope: dict, secret: bytes) -> dict:
    desc = json.dumps(sign(envelope, secret), ensure_ascii=False)
    if len(desc.encode()) > DESCRIPTION_BUDGET:
        raise CalpipeError(f"description {len(desc.encode())}B exceeds {DESCRIPTION_BUDGET}B budget")
    return {"title": title, "description": desc}


def make_req(tool: str, args: dict, secret: bytes, *, seq: int,
             ttl_seconds: int = 3600, now: int | None = None,
             req_id: str | None = None) -> dict:
    now = int(time.time()) if now is None else now
    rid = req_id or new_id()
    env = {"v": 1, "tool": tool, "args": args, "exp": now + ttl_seconds, "seq": seq}
    event = make_event(f"calpipe/1 req {rid}", env, secret)
    event["id"] = rid
    return event


def parse_event(event: dict, secret: bytes) -> Message:
    title = event.get("title", "")
    m = TITLE_RE.match(title.strip())
    if not m:
        raise BadEvent(f"not a calpipe title: {title!r}")
    kind, mid, cseq, ctotal = m.groups()
    try:
        env = json.loads(event.get("description") or "")
    except json.JSONDecodeError as e:
        raise BadEvent(f"description is not JSON: {e}") from e
    if env.get("v") != 1:
        raise BadEvent(f"unsupported envelope version: {env.get('v')!r}")
    verify(env, secret)
    if kind == "res" and cseq is None and env.get("chunked"):
        raise BadEvent("chunked res without seq/total in title")
    return Message(kind=kind, id=mid, envelope=env,
                   chunk_seq=int(cseq) if cseq else None,
                   chunk_total=int(ctotal) if ctotal else None,
                   event_id=event.get("event_id"))
