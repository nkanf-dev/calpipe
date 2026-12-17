//! Canonical JSON + HMAC-SHA256 envelope signing (same wire format as
//! calpipe/envelope.py: sorted keys, compact separators, UTF-8).

use hmac::{Hmac, KeyInit, Mac};
use serde_json::Value;
use sha2::Sha256;

type HmacSha256 = Hmac<Sha256>;

fn hex(bytes: &[u8]) -> String {
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        s.push_str(&format!("{:02x}", b));
    }
    s
}

/// Canonical bytes of a JSON value: sorted object keys (serde_json maps are
/// BTreeMap by default), compact separators, UTF-8 (no \\u escaping of non-ASCII).
pub fn canonical(v: &Value) -> Vec<u8> {
    serde_json::to_vec(v).expect("json serialize")
}

fn hmac_hex(v: &Value, secret: &[u8]) -> String {
    let mut mac = HmacSha256::new_from_slice(secret).expect("hmac key");
    mac.update(&canonical(v));
    hex(&mac.finalize().into_bytes())
}

/// Return a copy of `envelope` with a `mac` field added.
pub fn sign(envelope: Value, secret: &[u8]) -> Value {
    let mac = hmac_hex(&envelope, secret);
    let mut env = envelope;
    if let Some(obj) = env.as_object_mut() {
        obj.insert("mac".to_string(), Value::String(mac));
    }
    env
}

/// Verify the `mac` field of `envelope` (constant-time compare).
pub fn verify(envelope: &Value, secret: &[u8]) -> bool {
    let Some(mac) = envelope.get("mac").and_then(|v| v.as_str()) else {
        return false;
    };
    let mut env = envelope.clone();
    if let Some(obj) = env.as_object_mut() {
        obj.remove("mac");
    }
    let expect = hmac_hex(&env, secret);
    if mac.len() != expect.len() {
        return false;
    }
    let mut diff = 0u8;
    for (a, b) in mac.bytes().zip(expect.bytes()) {
        diff |= a ^ b;
    }
    diff == 0
}
