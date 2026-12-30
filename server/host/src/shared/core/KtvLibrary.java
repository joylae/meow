package core;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * KTV 用户侧持久化：已唱历史、KTV 收藏、历史弹幕/评论。
 * 单文件 ktv-library.json，所有读写经 DataPaths，坏 JSON 当空处理。
 */
public final class KtvLibrary {
    private static final String FILE = "ktv-library.json";
    private static final int MAX_HISTORY = 120;
    private static final int MAX_COMMENTS = 200;
    private static final int MAX_FAVORITES = 300;
    private static final Object LOCK = new Object();
    private static JSONObject cache;

    private KtvLibrary() {}

    private static JSONObject load() throws Exception {
        if (cache != null) return cache;
        JSONObject o = new JSONObject();
        try {
            String raw = DataPaths.read(FILE);
            if (raw != null && !raw.trim().isEmpty()) o = new JSONObject(raw);
        } catch (Exception e) {
            o = new JSONObject();
        }
        if (o.optJSONArray("history") == null) o.put("history", new JSONArray());
        if (o.optJSONArray("favorites") == null) o.put("favorites", new JSONArray());
        if (o.optJSONArray("comments") == null) o.put("comments", new JSONArray());
        cache = o;
        return o;
    }

    private static void save(JSONObject o) throws Exception {
        DataPaths.write(FILE, o.toString());
    }

    public static JSONObject snapshot() throws Exception {
        synchronized (LOCK) {
            JSONObject o = load();
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("history", o.optJSONArray("history"));
            out.put("favorites", o.optJSONArray("favorites"));
            out.put("comments", o.optJSONArray("comments"));
            return out;
        }
    }

    private static JSONObject entryDescriptor(JSONObject e) throws Exception {
        JSONObject d = new JSONObject();
        d.put("trackId", e.optString("trackId", ""));
        d.put("title", e.optString("title", "未知歌曲"));
        d.put("artists", e.optJSONArray("artists") == null ? new JSONArray() : e.optJSONArray("artists"));
        d.put("mediaKind", e.optString("mediaKind", "audio"));
        d.put("singer", e.optString("singer", ""));
        d.put("at", System.currentTimeMillis());
        JSONObject online = e.optJSONObject("online");
        if (online != null) {
            JSONObject o = new JSONObject();
            o.put("platform", online.optString("platform", ""));
            o.put("remoteId", online.optString("remoteId", ""));
            o.put("title", online.optString("title", ""));
            o.put("artists", online.optJSONArray("artists") == null ? new JSONArray() : online.optJSONArray("artists"));
            o.put("album", online.optString("album", ""));
            o.put("coverUrl", online.optString("coverUrl", ""));
            o.put("mediaKind", online.optString("mediaKind", "audio"));
            o.put("sourceLabel", online.optString("sourceLabel", ""));
            if (online.optJSONObject("extra") != null) o.put("extra", online.optJSONObject("extra"));
            d.put("online", o);
        }
        return d;
    }

    private static String itemKey(JSONObject d) {
        JSONObject online = d.optJSONObject("online");
        if (online != null) return "online:" + online.optString("platform", "") + ":" + online.optString("remoteId", "");
        return "local:" + d.optString("trackId", d.optString("title", ""));
    }

    /** 记录一次已唱（按 entryId 去重；同曲目前后两次进入由 room service 调用方传入不同 id 时仍保留一条最近）。 */
    public static void addHistory(JSONObject entry, String entryId) throws Exception {
        if (entry == null) return;
        synchronized (LOCK) {
            JSONObject o = load();
            JSONArray arr = o.optJSONArray("history");
            JSONObject d = entryDescriptor(entry);
            d.put("entryId", entryId == null ? "" : entryId);
            for (int i = arr.length() - 1; i >= 0; i--) {
                JSONObject old = arr.optJSONObject(i);
                if (old != null && d.optString("entryId", "").equals(old.optString("entryId", ""))
                        && !d.optString("entryId", "").isEmpty()) {
                    return;
                }
            }
            arr.put(d);
            while (arr.length() > MAX_HISTORY) arr.remove(0);
            o.put("history", arr);
            save(o);
        }
    }

    public static JSONObject toggleFavorite(JSONObject item) throws Exception {
        synchronized (LOCK) {
            JSONObject o = load();
            JSONArray arr = o.optJSONArray("favorites");
            JSONObject d = item == null ? new JSONObject() : new JSONObject(item.toString());
            if (d.optString("title", "").isEmpty()) return MusicLibrary.err("bad_request", "缺少歌曲信息");
            String key = itemKey(d);
            d.put("key", key);
            d.put("at", System.currentTimeMillis());
            boolean removed = false;
            for (int i = arr.length() - 1; i >= 0; i--) {
                JSONObject old = arr.optJSONObject(i);
                if (old != null && key.equals(itemKey(old))) {
                    arr.remove(i);
                    removed = true;
                }
            }
            if (!removed) {
                arr.put(d);
                while (arr.length() > MAX_FAVORITES) arr.remove(0);
            }
            o.put("favorites", arr);
            save(o);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("favorited", !removed);
            out.put("key", key);
            out.put("favorites", arr);
            return out;
        }
    }

    public static void addComment(JSONObject msg, String roomId, String trackTitle) {
        try {
            synchronized (LOCK) {
                JSONObject o = load();
                JSONArray arr = o.optJSONArray("comments");
                JSONObject d = new JSONObject();
                d.put("text", msg.optString("text", ""));
                d.put("color", msg.optString("color", "#ffffff"));
                d.put("style", msg.optString("style", "scroll"));
                d.put("size", msg.optString("size", "normal"));
                d.put("sender", msg.optString("sender", ""));
                d.put("at", msg.optLong("at", System.currentTimeMillis()));
                d.put("roomId", roomId == null ? "" : roomId);
                d.put("trackTitle", trackTitle == null ? "" : trackTitle);
                arr.put(d);
                while (arr.length() > MAX_COMMENTS) arr.remove(0);
                o.put("comments", arr);
                save(o);
            }
        } catch (Exception e) {
            MusicLog.warn("ktv", "save comment failed: " + e.getMessage());
        }
    }

    public static void clearHistory() throws Exception {
        synchronized (LOCK) {
            JSONObject o = load();
            o.put("history", new JSONArray());
            save(o);
        }
    }
}