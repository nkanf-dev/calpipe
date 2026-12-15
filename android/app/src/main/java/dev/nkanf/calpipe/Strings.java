package dev.nkanf.calpipe;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * i18n string table: zh + en, follows system language by default,
 * manual override in Settings (system / 中文 / English).
 * Log content itself is never translated.
 */
final class Strings {
    private Strings() {}

    private static final Map<String, String[]> T = new HashMap<>();
    private static boolean zh = true;

    private static void put(String k, String zhText, String enText) {
        T.put(k, new String[]{zhText, enText});
    }

    static {
        put("tagline", "日历上的 shell · v%s", "shell over calendar · v%s");
        put("nav_status", "状态", "Status");
        put("nav_log", "日志", "Log");
        put("nav_settings", "设置", "Settings");
        put("running", "运行中", "Running");
        put("executing", "执行中", "Executing");
        put("stopped", "已停止", "Stopped");
        put("backend_line", "后端：%s", "Backend: %s");
        put("meta_line", "密钥 %s · 扫描 %s · 电量 %d%%\n心跳 %s · 日历权限 %s",
                "Secret %s · scan %s · battery %d%%\nHeartbeat %s · calendar permission %s");
        put("secret_set", "已设置", "set");
        put("secret_not_set", "未设置", "NOT SET");
        put("scan_on", "2s + observer", "2s + observer");
        put("scan_off", "关", "off");
        put("hb_never", "尚未写入", "not written yet");
        put("hb_ago", "%ds 前", "%ds ago");
        put("granted", "已授予", "granted");
        put("missing", "缺失", "MISSING");
        put("last_execution", "最近执行", "Last execution");
        put("none_yet", "暂无", "none yet");
        put("start_daemon", "启动 daemon", "Start daemon");
        put("stop_daemon", "停止 daemon（杀开关）", "Stop daemon (kill switch)");
        put("scan_now", "立即扫描", "Scan now");
        put("overlay", "悬浮窗", "Overlay");
        put("daemon_not_running", "daemon 未运行", "Daemon is not running");
        // log page
        put("copy_log", "复制日志", "Copy log");
        put("clear", "清空", "Clear");
        put("log_copied", "日志已复制", "Log copied");
        put("filter_all", "全部", "All");
        put("filter_commands", "命令", "Commands");
        put("filter_system", "系统", "System");
        put("no_commands", "还没有命令记录。agent 发来 shell 请求后，输入和输出会出现在这里。",
                "No commands yet. When the agent sends a shell request, its input and output appear here.");
        put("expand", "展开全文", "Show full output");
        put("collapse", "收起", "Collapse");
        put("exit_label", "exit %d", "exit %d");
        put("truncated", "输出已截断", "truncated");
        put("no_output", "（无输出）", "(no output)");
        // settings
        put("shell_backend", "Shell 后端", "Shell backend");
        put("request_shizuku", "申请 Shizuku 权限", "Request Shizuku permission");
        put("pairing_secret", "配对密钥", "Pairing secret");
        put("secret", "密钥", "Secret");
        put("paste_secret_hint", "粘贴密钥到这里", "Paste secret here");
        put("save_pasted", "保存粘贴的", "Save pasted");
        put("generate_copy", "生成并复制", "Generate + copy");
        put("clear_secret", "清除密钥", "Clear secret");
        put("secret_cleared", "密钥已清除", "Secret cleared");
        put("secret_saved", "密钥已保存", "Secret saved");
        put("secret_generated", "新密钥已生成并复制", "New secret generated and copied");
        put("system", "系统", "System");
        put("overlay_ball", "悬浮球", "Overlay ball");
        put("on", "开", "On");
        put("off", "关", "Off");
        put("permission", "权限", "permission");
        put("battery_exemption", "电池豁免", "Battery exemption");
        put("request", "申请", "Request");
        put("calendar_permission", "日历权限", "Calendar permission");
        put("app_settings", "应用设置", "App settings");
        put("battery_granted", "电池豁免已授予", "Battery exemption already granted");
        put("not_granted", "未授予", "Not granted");
        put("language", "语言", "Language");
        put("lang_system", "跟随系统", "System");
        put("guide", "使用引导", "Guide");
        put("guide_sub", "重新查看首次设置引导", "Replay the first-run setup guide");
        put("open", "打开", "Open");
        put("dismiss", "关闭", "Dismiss");
        // overlay
        put("open_app", "打开应用", "Open app");
        put("close", "关闭", "Close");
        put("overlay_notif", "悬浮状态球；长按小球关闭",
                "floating status ball; long-press ball to close");
        put("recent_commands", "最近命令", "Recent commands");
        // guide
        put("guide_skip", "跳过", "Skip");
        put("guide_next", "下一步", "Next");
        put("guide_done", "完成", "Done");
        put("guide_back", "上一步", "Back");
        put("g1_title", "calpipe 是什么",
                "What calpipe is");
        put("g1_body", "calpipe 把日历事件当消息队列：agent 往日历里写一条带签名的请求，这台手机上的 daemon 执行 shell 命令，再把结果写回日历。不用隧道、不用公网，往返几秒。\n\n协议事件全放在 2099 年的专用日历里，不干扰你的正常日程。",
                "calpipe uses calendar events as a message queue: the agent writes a signed request into the calendar, the daemon on this phone runs the shell command, and writes the result back. No tunnel, no public endpoint, a few seconds round trip.\n\nProtocol events live in a dedicated calendar dated 2099, so they never pollute your real schedule.");
        put("g2_title", "权限",
                "Permissions");
        put("g2_body", "需要四样：\n\n· 日历读写——收请求、写结果，这是传输层本身\n· 通知——daemon 前台服务常驻通知\n· 悬浮窗——状态小球（可选）\n· 电池豁免——防止系统在 doze 时杀掉 daemon\n\n点下面按钮逐个授予，都可以跳过，之后在设置里补。",
                "Four things:\n\n· Calendar read/write — receive requests, write results; this is the transport itself\n· Notifications — the daemon's foreground-service notice\n· Overlay — the status ball (optional)\n· Battery exemption — stops the system killing the daemon in doze\n\nGrant them below, or skip and do it later in Settings.");
        put("g2_action", "授予日历和通知权限", "Grant calendar + notification");
        put("g2_action2", "申请电池豁免", "Request battery exemption");
        put("g3_title", "配对密钥",
                "Pairing secret");
        put("g3_body", "每条请求都带 HMAC 签名，密钥是唯一的门。谁拿着密钥又能写你的日历，谁就能在这台手机上跑 shell——认真对待它。\n\n生成密钥后复制，粘贴到 agent 侧的密钥存储里（不要发到聊天里）。两边一致才通。",
                "Every request carries an HMAC signature; the secret is the only gate. Whoever holds it and can write your calendar can run shell on this phone — treat it accordingly.\n\nGenerate a secret, copy it, and paste it into the agent side's secret store (not into chat). Both sides must match.");
        put("g3_action", "生成并复制密钥", "Generate + copy secret");
        put("g4_title", "Shell 后端",
                "Shell backend");
        put("g4_body", "两条路：\n\n· Root——su 执行，uid 0，能力完整\n· Shizuku——以 shell 身份执行（Shizuku 若以 root 启动则也是 uid 0），没 root 的机器也能用\n\n之后随时可以在设置里切换。",
                "Two options:\n\n· Root — runs via su, uid 0, full capability\n· Shizuku — runs as shell (uid 0 if Shizuku itself was started as root); works without root\n\nSwitch any time in Settings.");
        put("g5_title", "启动 daemon",
                "Start the daemon");
        put("g5_body", "启动后 daemon 常驻：observer 实时扫新请求，2 秒轮询兜底。状态页有杀开关，停了就不再执行任何请求。\n\nagent 发第一条 echo 请求，日志页能看到命令的输入和输出，就通了。",
                "Once started, the daemon stays resident: an observer scans for new requests in real time, with a 2s poll fallback. The kill switch on the Status page stops all execution.\n\nWhen the agent sends its first echo request, the Log page shows the command's input and output — then you're live.");
        put("g5_action", "启动 daemon", "Start daemon");
    }

    /** mode: "system" | "zh" | "en" */
    static void init(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("calpipe", Context.MODE_PRIVATE);
        String mode = p.getString("lang", "system");
        if ("zh".equals(mode)) zh = true;
        else if ("en".equals(mode)) zh = false;
        else zh = Locale.getDefault().getLanguage().startsWith("zh");
    }

    static String mode(Context ctx) {
        return ctx.getSharedPreferences("calpipe", Context.MODE_PRIVATE)
                .getString("lang", "system");
    }

    static void setMode(Context ctx, String mode) {
        ctx.getSharedPreferences("calpipe", Context.MODE_PRIVATE)
                .edit().putString("lang", mode).apply();
        init(ctx);
    }

    static String t(String key) {
        String[] v = T.get(key);
        if (v == null) return key;
        return zh ? v[0] : v[1];
    }

    static String f(String key, Object... args) {
        return String.format(Locale.US, t(key), args);
    }
}
