package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 音乐 / 洛雪 / KTV 的统一日志与观测入口。
 *
 * <p>写到 {@link LogBuffer}（tag 用 music / lx / ktv），这样网页「日志」页和
 * `/api/music/diagnostics` 都能看到最近一次失败原因，而不用 ssh 看 stdout。
 * 只统计计数与耗时，不记录完整带签名 URL 或 token；日志文本由 LogBuffer 统一脱敏。
 */
public final class MusicLog {

    private static final Map<String, AtomicLong> COUNTERS = new ConcurrentHashMap<>();

    private MusicLog() {
    }

    public static void info(String tag, String msg) {
        LogBuffer.info(tag, sanitize(msg));
    }

    public static void warn(String tag, String msg) {
        LogBuffer.warn(tag, sanitize(msg));
    }

    public static void error(String tag, String msg) {
        LogBuffer.error(tag, sanitize(msg));
    }

    public static void error(String tag, String msg, Throwable t) {
        if (t == null) {
            error(tag, msg);
            return;
        }
        String detail = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
        error(tag, msg + " | " + detail);
    }

    /** 计数器：成功/失败各记一笔，供诊断接口定位是搜索、解析还是房间命令出问题。 */
    public static void count(String key, boolean ok) {
        if (key == null || key.isEmpty()) return;
        inc(key + ".total");
        inc(key + (ok ? ".ok" : ".fail"));
    }

    public static void inc(String key) {
        if (key == null || key.isEmpty()) return;
        AtomicLong v = COUNTERS.get(key);
        if (v == null) {
            v = new AtomicLong();
            AtomicLong prev = COUNTERS.putIfAbsent(key, v);
            if (prev != null) v = prev;
        }
        v.incrementAndGet();
    }

    public static JSONObject metrics() throws Exception {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, AtomicLong> e : COUNTERS.entrySet()) {
            o.put(e.getKey(), e.getValue().get());
        }
        return o;
    }

    public static JSONArray recent(String tag, int limit) {
        try {
            return LogBuffer.query(null, tag, 0, Math.max(1, Math.min(limit, 80)));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** 诊断摘要：最近日志 + 整体计数；不含敏感值。 */
    public static JSONObject snapshot(int perTag) throws Exception {
        JSONObject o = new JSONObject();
        o.put("metrics", metrics());
        JSONObject recent = new JSONObject();
        recent.put("music", recent("music", perTag));
        recent.put("lx", recent("lx", perTag));
        recent.put("ktv", recent("ktv", perTag));
        recent.put("speaker", recent("speaker", perTag));
        o.put("recentLogs", recent);
        return o;
    }

    private static String sanitize(String s) {
        if (s == null) return "";
        String r = s.replace('\r', ' ').replace('\n', ' ');
        return r.length() > 600 ? r.substring(0, 600) + "…" : r;
    }
}