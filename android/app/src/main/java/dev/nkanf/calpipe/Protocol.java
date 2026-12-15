package dev.nkanf.calpipe;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Envelope signing/verification and res chunking, mirroring calpipe/*.py. */
public final class Protocol {
    public static final Pattern TITLE_RE = Pattern.compile(
            "^calpipe/1 (req|res|ack|hb|cap) ([a-z2-7]{8}|phone)(?: (\\d+)/(\\d+))?$");
    // Description budget per res event. Measured 256KB no truncation locally;
    // 32KB is the conservative daemon-v1 budget (agent parse has no cap).
    public static final int DESCRIPTION_BUDGET = 32768;
    private static final int CHUNK_PAYLOAD = 30000;

    private Protocol() {}

    public static String hmacHex(String secret, JSONObject envWithoutMac) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            // Agent side: key is the secret string's UTF-8 bytes (not decoded).
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            byte[] out = mac.doFinal(Canonical.of(envWithoutMac)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : out) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Returns description JSON string; unsigned if secret is null/empty. */
    public static String signToDescription(JSONObject env, String secret) {
        try {
            JSONObject copy = new JSONObject(env.toString());
            copy.remove("mac");
            if (secret != null && !secret.isEmpty())
                copy.put("mac", hmacHex(secret, copy));
            return copy.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean verify(JSONObject env, String secret) {
        try {
            String mac = env.optString("mac", "");
            if (mac.isEmpty() || secret == null || secret.isEmpty()) return false;
            JSONObject copy = new JSONObject(env.toString());
            copy.remove("mac");
            String expect = hmacHex(secret, copy);
            return MessageDigest.isEqual(mac.getBytes(StandardCharsets.UTF_8),
                    expect.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    public static final class Event {
        public final String title;
        public final String description;
        Event(String t, String d) { title = t; description = d; }
    }

    /** Build res event(s) for a result body, mirroring chunking.make_res_events. */
    public static List<Event> makeResEvents(String reqId, byte[] body, String secret,
                                            long seq, String status) {
        String enc;
        String text;
        String plainText = null;
        try {
            plainText = new String(body, StandardCharsets.UTF_8);
            // round-trip check for validity, mirroring Python decode()
            if (!java.util.Arrays.equals(
                    plainText.getBytes(StandardCharsets.UTF_8), body))
                plainText = null;
        } catch (Exception ignored) { plainText = null; }
        String b64 = Base64.getEncoder().encodeToString(body);
        String gz = Base64.getEncoder().encodeToString(gzip(body));
        if (plainText != null && plainText.getBytes(StandardCharsets.UTF_8).length
                <= CHUNK_PAYLOAD
                && plainText.length() <= gz.length()) {
            enc = "utf8"; text = plainText;
        } else if (gz.length() <= b64.length()) {
            enc = "gzip+b64"; text = gz;
        } else {
            enc = "b64"; text = b64;
        }
        List<Event> events = new ArrayList<>();
        try {
            if (text.length() <= CHUNK_PAYLOAD) {
                JSONObject env = new JSONObject();
                env.put("v", 1); env.put("status", status);
                env.put("enc", enc); env.put("body", text); env.put("seq", seq);
                events.add(new Event("calpipe/1 res " + reqId,
                        signToDescription(env, secret)));
                return events;
            }
            int total = (text.length() + CHUNK_PAYLOAD - 1) / CHUNK_PAYLOAD;
            for (int i = 0; i < total; i++) {
                String chunk = text.substring(i * CHUNK_PAYLOAD,
                        Math.min(text.length(), (i + 1) * CHUNK_PAYLOAD));
                JSONObject env = new JSONObject();
                env.put("v", 1); env.put("status", status);
                env.put("enc", enc); env.put("body", chunk);
                env.put("seq", seq); env.put("chunked", true);
                events.add(new Event(
                        "calpipe/1 res " + reqId + " " + (i + 1) + "/" + total,
                        signToDescription(env, secret)));
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return events;
    }

    private static byte[] gzip(byte[] body) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
                gz.write(body);
            }
            return bos.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static Matcher matchTitle(String title) {
        if (title == null) return null;
        Matcher m = TITLE_RE.matcher(title.trim());
        return m.matches() ? m : null;
    }
}
