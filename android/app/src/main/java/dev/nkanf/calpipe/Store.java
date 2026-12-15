package dev.nkanf.calpipe;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Persistent daemon state in app-private storage:
 * secret + enabled flag (SharedPreferences), executed-id dedupe store with
 * results (state.json), monotonic seq. The dedupe store is load-bearing
 * (PROTOCOL.md section 10): replay protection depends on it surviving.
 */
public final class Store {
    private static final String PREFS = "calpipe";
    private static final int MAX_EXECUTED = 100;
    private static final long RETENTION_MS = 7L * 24 * 3600 * 1000;

    private final Context ctx;
    private JSONObject state; // {seq, last_executed_id, executed:{id:{...}}}

    public Store(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        load();
    }

    // --- prefs: secret / enabled ---
    private SharedPreferences prefs() {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public String secret() { return prefs().getString("secret", ""); }

    public void setSecret(String s) {
        prefs().edit().putString("secret", s == null ? "" : s.trim()).apply();
    }

    /** Shell backend: "root" (su, uid 0) or "shizuku" (shell, uid 2000). */
    public String backend() { return prefs().getString("backend", "root"); }

    public void setBackend(String b) {
        prefs().edit().putString("backend", b).apply();
    }

    public boolean overlayEnabled() {
        return prefs().getBoolean("overlay", false);
    }

    public void setOverlayEnabled(boolean e) {
        prefs().edit().putBoolean("overlay", e).apply();
    }

    public boolean enabled() { return prefs().getBoolean("enabled", false); }

    public boolean guideDone() { return prefs().getBoolean("guide_done", false); }

    public void setGuideDone(boolean d) {
        prefs().edit().putBoolean("guide_done", d).apply();
    }

    public void setEnabled(boolean e) {
        prefs().edit().putBoolean("enabled", e).apply();
    }

    // --- state.json ---
    private File stateFile() { return new File(ctx.getFilesDir(), "state.json"); }

    private synchronized void load() {
        try {
            File f = stateFile();
            if (f.exists()) {
                byte[] buf = new byte[(int) f.length()];
                try (FileInputStream in = new FileInputStream(f)) {
                    int off = 0, n;
                    while ((n = in.read(buf, off, buf.length - off)) > 0) off += n;
                }
                state = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            LogBus.log("state load failed, starting fresh: " + e);
        }
        if (state == null) state = new JSONObject();
        try {
            if (!state.has("executed")) state.put("executed", new JSONObject());
            if (!state.has("seq")) state.put("seq", 0L);
        } catch (Exception ignored) {}
    }

    private synchronized void save() {
        try {
            File tmp = new File(ctx.getFilesDir(), "state.json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(state.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(stateFile())) {
                try (FileOutputStream out = new FileOutputStream(stateFile())) {
                    out.write(state.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception e) {
            LogBus.log("state save FAILED: " + e);
        }
    }

    public synchronized long nextSeq() {
        long s = state.optLong("seq", 0) + 1;
        try { state.put("seq", s); } catch (Exception ignored) {}
        save();
        return s;
    }

    public synchronized String lastExecutedId() {
        return state.optString("last_executed_id", "");
    }

    /** Record for an id, or null. Fields: status, body, req_event_id, ts, done. */
    public synchronized JSONObject executedRecord(String id) {
        JSONObject rec = state.optJSONObject("executed") == null ? null
                : state.optJSONObject("executed").optJSONObject(id);
        if (rec == null) return null;
        try { return new JSONObject(rec.toString()); }
        catch (Exception e) { return null; }
    }

    public synchronized void putRecord(String id, String status, String body,
                                       long reqEventId, boolean done) {
        try {
            JSONObject rec = new JSONObject();
            rec.put("status", status);
            rec.put("body", body);
            rec.put("req_event_id", reqEventId);
            rec.put("ts", System.currentTimeMillis());
            rec.put("done", done);
            state.getJSONObject("executed").put(id, rec);
            if (done) state.put("last_executed_id", id);
            pruneLocked();
        } catch (Exception e) {
            LogBus.log("putRecord failed: " + e);
        }
        save();
    }

    private void pruneLocked() {
        try {
            JSONObject ex = state.getJSONObject("executed");
            long cutoff = System.currentTimeMillis() - RETENTION_MS;
            List<String> ids = new ArrayList<>();
            Iterator<String> it = ex.keys();
            while (it.hasNext()) ids.add(it.next());
            for (String id : ids) {
                JSONObject rec = ex.optJSONObject(id);
                if (rec != null && rec.optLong("ts", 0) < cutoff) ex.remove(id);
            }
            // cap count, oldest first
            ids.clear();
            it = ex.keys();
            while (it.hasNext()) ids.add(it.next());
            ids.sort((a, b) -> Long.compare(
                    ex.optJSONObject(a).optLong("ts", 0),
                    ex.optJSONObject(b).optLong("ts", 0)));
            while (ids.size() > MAX_EXECUTED) ex.remove(ids.remove(0));
        } catch (Exception ignored) {}
    }
}
