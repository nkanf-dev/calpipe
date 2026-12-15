"""calpipe agent-side wrapper. See PROTOCOL.md."""
from .call import collect_search, req_json
from .chunking import Incomplete, make_res_events, reassemble
from .client import Client, Request
from .envelope import (BadEvent, BadMac, CalpipeError, Message, load_secret,
                       make_req, new_id, parse_event)

__all__ = ["Client", "Request", "Message", "make_req", "parse_event",
           "make_res_events", "reassemble", "Incomplete", "load_secret",
           "new_id", "CalpipeError", "BadMac", "BadEvent",
           "req_json", "collect_search"]
