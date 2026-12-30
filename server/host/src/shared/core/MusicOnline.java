package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

/**
 * 公开音乐平台检索与榜单聚合（不依赖用户登录/凭据）。
 *
 * <p>生态参考：KTVyrps 用酷我/QQ/网易云/酷狗公开搜索 + LX 解析；
 * home-ktv-system 用 QQ/酷狗/网易云榜单作为热歌来源。这里只取公开检索/榜单元数据，
 * 播放地址统一交给 {@link MusicLx} 用用户自己导入的 LX 源解析，不内置盗版源。
 */
public final class MusicOnline {

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0";
    private static final Map<String, Object[]> CHART_CACHE = new HashMap<>(); // type -> {at, JSONArray}

    private MusicOnline() {
    }

    public static JSONObject searchAll(String kw, boolean withItunes) {
        long t0 = System.currentTimeMillis();
        JSONArray items = new JSONArray();
        JSONArray errors = new JSONArray();
        JSONObject counts = new JSONObject();
        try {
            int wy = addNetEase(kw, items, errors);
            counts.put("wy", wy);
            int tx = addQQSearch(kw, items, errors);
            counts.put("tx", tx);
            int kg = addKugouSearch(kw, items, errors);
            counts.put("kg", kg);
            int it = withItunes ? addITunes(kw, items, errors) : 0;
            if (withItunes) counts.put("itunes", it);
            boolean ok = (wy + tx + kg + it) > 0;
            MusicLog.count("music.search", ok);
            MusicLog.info("music", "online search kw=" + trim(kw, 40) + " wy=" + wy + " tx=" + tx
                    + " kg=" + kg + " itunes=" + it + " errors=" + errors.length()
                    + " ms=" + (System.currentTimeMillis() - t0));
        } catch (Exception e) {
            MusicLog.count("music.search", false);
            MusicLog.error("music", "online search error: " + e.getMessage());
            try {
                errors.put(e.getMessage());
            } catch (Exception ignored) {
            }
        }
        try {
            JSONObject out = MusicLibrary.ok("items", items);
            out.put("counts", counts);
            out.put("errors", errors);
            out.put("elapsedMs", System.currentTimeMillis() - t0);
            // 兼容旧前端字段
            Object wy = counts.opt("wy");
            Object it = counts.opt("itunes");
            out.put("netease", wy instanceof Number ? ((Number) wy).intValue() : 0);
            out.put("itunes", it instanceof Number ? ((Number) it).intValue() : 0);
            return out;
        } catch (Exception e) {
            return MusicOnline.errResult("search_failed", String.valueOf(e.getMessage()));
        }
    }

    public static JSONArray searchForKtv(String kw, int limit) {
        JSONArray out = new JSONArray();
        try {
            int lim = Math.max(1, Math.min(limit, 45));
            JSONArray wy = new JSONArray();
            JSONArray tx = new JSONArray();
            JSONArray kg = new JSONArray();
            JSONArray err = new JSONArray();
            addNetEase(kw, wy, err);
            addQQSearch(kw, tx, err);
            addKugouSearch(kw, kg, err);
            // 平台交错合并，避免限额全被第一个平台占满
            for (int i = 0; out.length() < lim && (i < wy.length() || i < tx.length() || i < kg.length()); i++) {
                if (i < wy.length() && out.length() < lim) out.put(wy.opt(i));
                if (i < tx.length() && out.length() < lim) out.put(tx.opt(i));
                if (i < kg.length() && out.length() < lim) out.put(kg.opt(i));
            }
        } catch (Exception e) {
            MusicLog.warn("music", "ktv online search error: " + e.getMessage());
        }
        return out;
    }

    public static JSONArray searchBiliForKtv(String kw, int limit) {
        try {
            String q = kw.trim() + " KTV 伴奏";
            JSONArray arr = MusicLx.biliSearch(q, limit);
            if (arr.length() == 0) arr = MusicLx.biliSearch(kw.trim() + " MV", limit);
            MusicLog.count("music.biliSearch", arr.length() > 0);
            return arr;
        } catch (Exception e) {
            MusicLog.count("music.biliSearch", false);
            MusicLog.warn("music", "bili search failed: " + e.getMessage());
            return new JSONArray();
        }
    }

    // ------------------------------------------------------------ 平台搜索

    private static int addNetEase(String kw, JSONArray items, JSONArray errors) {
        try {
            String url = "https://music.163.com/api/search/get/web?s="
                    + URLEncoder.encode(kw, "UTF-8") + "&type=1&limit=20&offset=0";
            JSONObject root = new JSONObject(httpGet(url, "https://music.163.com/", 4500));
            JSONObject result = root.optJSONObject("result");
            JSONArray songs = result == null ? null : result.optJSONArray("songs");
            if (songs == null) return 0;
            int n = 0;
            for (int i = 0; i < songs.length() && n < 20; i++) {
                JSONObject s = songs.optJSONObject(i);
                if (s == null) continue;
                String id = s.optString("id", "");
                if (id.isEmpty()) continue;
                JSONArray ar = new JSONArray();
                JSONArray artists = s.optJSONArray("artists");
                if (artists != null) {
                    for (int j = 0; j < artists.length(); j++) {
                        JSONObject a = artists.optJSONObject(j);
                        if (a != null && !a.optString("name", "").isEmpty()) ar.put(a.optString("name", ""));
                    }
                }
                JSONObject al = s.optJSONObject("album");
                JSONObject extra = new JSONObject();
                extra.put("songId", id);
                items.put(makeItem("wy", id, s.optString("name", "未知歌曲"), ar,
                        al == null ? "" : al.optString("name", ""),
                        al == null ? "" : al.optString("picUrl", ""),
                        s.optLong("duration", 0), "", true, "网易云 / 洛雪源", extra, "audio"));
                n++;
            }
            return n;
        } catch (Exception e) {
            try { errors.put("netease: " + trim(e.getMessage(), 100)); } catch (Exception ignored) {}
            return 0;
        }
    }

    private static int addQQSearch(String kw, JSONArray items, JSONArray errors) {
        try {
            String url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?w="
                    + URLEncoder.encode(kw, "UTF-8") + "&format=json&p=1&n=15&cr=1&new_json=1";
            JSONObject root = new JSONObject(httpGet(url, "https://y.qq.com/", 4500));
            JSONObject data = root.optJSONObject("data");
            JSONObject song = data == null ? null : data.optJSONObject("song");
            JSONArray list = song == null ? null : song.optJSONArray("list");
            if (list == null) return 0;
            int n = 0;
            for (int i = 0; i < list.length() && n < 15; i++) {
                JSONObject s = list.optJSONObject(i);
                if (s == null) continue;
                String mid = s.optString("mid", s.optString("songmid", ""));
                if (mid.isEmpty()) continue;
                JSONObject file = s.optJSONObject("file");
                String mediaMid = file == null ? "" : file.optString("strMediaMid", file.optString("media_mid", ""));
                if (mediaMid.isEmpty()) mediaMid = mid;
                JSONObject album = s.optJSONObject("album");
                String albumMid = album == null ? "" : album.optString("mid", "");
                JSONArray ar = new JSONArray();
                JSONArray singers = s.optJSONArray("singer");
                if (singers != null) {
                    for (int j = 0; j < singers.length(); j++) {
                        JSONObject a = singers.optJSONObject(j);
                        if (a != null && !a.optString("name", "").isEmpty()) ar.put(a.optString("name", ""));
                    }
                }
                JSONObject extra = new JSONObject();
                extra.put("strMediaMid", mediaMid);
                extra.put("mediaMid", mediaMid);
                extra.put("albumMid", albumMid);
                if (s.has("id")) extra.put("songId", s.optLong("id", 0));
                long dur = s.optLong("interval", 0) * 1000L;
                items.put(makeItem("tx", mid, s.optString("name", s.optString("title", "未知歌曲")), ar,
                        album == null ? "" : album.optString("name", ""), "", dur, "", true,
                        "QQ 音乐 / 洛雪源", extra, "audio"));
                n++;
            }
            return n;
        } catch (Exception e) {
            try { errors.put("qq: " + trim(e.getMessage(), 100)); } catch (Exception ignored) {}
            return 0;
        }
    }

    private static int addKugouSearch(String kw, JSONArray items, JSONArray errors) {
        try {
            String url = "http://mobilecdn.kugou.com/api/v3/search/song?keyword="
                    + URLEncoder.encode(kw, "UTF-8") + "&page=1&pagesize=15&showtype=1";
            JSONObject root = new JSONObject(httpGet(url, "", 4500));
            if (root.optInt("errcode", 0) != 0) return 0;
            JSONObject data = root.optJSONObject("data");
            JSONArray list = data == null ? null : data.optJSONArray("info");
            if (list == null) return 0;
            int n = 0;
            for (int i = 0; i < list.length() && n < 15; i++) {
                JSONObject s = list.optJSONObject(i);
                if (s == null) continue;
                String hash = s.optString("FileHash", s.optString("hash", s.optString("HQFileHash", "")));
                if (hash.isEmpty()) continue;
                String audioId = s.optString("audio_id", s.optString("Audioid", ""));
                String rid = audioId.isEmpty() ? hash : audioId;
                JSONArray ar = new JSONArray();
                String singer = s.optString("singername", "");
                if (!singer.isEmpty()) ar.put(singer);
                JSONObject extra = new JSONObject();
                extra.put("hash", hash);
                extra.put("hqHash", s.optString("HQFileHash", s.optString("320hash", "")));
                extra.put("sqHash", s.optString("SQFileHash", s.optString("sqhash", "")));
                extra.put("mvHash", s.optString("mvhash", ""));
                extra.put("audioId", audioId);
                String cover = "";
                JSONObject trans = s.optJSONObject("trans_param");
                if (trans != null) {
                    cover = trans.optString("union_cover", "");
                    if (!cover.isEmpty()) cover = cover.replace("{size}", "400");
                }
                long dur = s.optLong("duration", 0) * 1000L;
                items.put(makeItem("kg", rid, s.optString("songname", "未知歌曲"), ar,
                        s.optString("album_name", ""), cover, dur, "", true,
                        "酷狗 / 洛雪源", extra, "audio"));
                n++;
            }
            return n;
        } catch (Exception e) {
            try { errors.put("kugou: " + trim(e.getMessage(), 100)); } catch (Exception ignored) {}
            return 0;
        }
    }

    private static int addITunes(String kw, JSONArray items, JSONArray errors) {
        try {
            String url = "https://itunes.apple.com/search?term=" + URLEncoder.encode(kw, "UTF-8")
                    + "&media=music&entity=song&limit=10&country=CN";
            JSONObject root = new JSONObject(httpGet(url, "", 4500));
            JSONArray results = root.optJSONArray("results");
            if (results == null) return 0;
            int n = 0;
            for (int i = 0; i < results.length() && n < 10; i++) {
                JSONObject s = results.optJSONObject(i);
                if (s == null) continue;
                String preview = s.optString("previewUrl", "");
                if (preview.isEmpty()) continue;
                String rid = String.valueOf(s.optLong("trackId", 0));
                JSONArray ar = new JSONArray();
                if (!s.optString("artistName", "").isEmpty()) ar.put(s.optString("artistName", ""));
                String art = s.optString("artworkUrl100", "");
                if (!art.isEmpty()) art = art.replace("100x100", "300x300");
                items.put(makeItem("itunes", rid, s.optString("trackName", "未知歌曲"), ar,
                        s.optString("collectionName", ""), art, s.optLong("trackTimeMillis", 0),
                        preview, false, "公开试听", new JSONObject(), "audio"));
                n++;
            }
            return n;
        } catch (Exception e) {
            try { errors.put("itunes: " + trim(e.getMessage(), 100)); } catch (Exception ignored) {}
            return 0;
        }
    }

    private static JSONObject makeItem(String platform, String remoteId, String title, JSONArray artists,
                                       String album, String cover, long durMs, String preview,
                                       boolean lxCapable, String sourceLabel, JSONObject extra,
                                       String mediaKind) throws Exception {
        JSONObject item = new JSONObject();
        item.put("id", platform + ":" + remoteId);
        item.put("platform", platform);
        item.put("remoteId", remoteId);
        item.put("title", title == null || title.isEmpty() ? "未知歌曲" : title);
        item.put("artists", artists == null ? new JSONArray() : artists);
        item.put("album", album == null ? "" : album);
        item.put("coverUrl", cover == null ? "" : cover);
        item.put("durationMs", Math.max(0, durMs));
        item.put("previewUrl", preview == null ? "" : preview);
        item.put("lxCapable", lxCapable);
        item.put("mediaKind", mediaKind);
        item.put("source", platform);
        item.put("sourceLabel", sourceLabel);
        if (extra != null && extra.length() > 0) item.put("extra", extra);
        JSONObject ktv = new JSONObject();
        ktv.put("mediaKind", mediaKind);
        ktv.put("vocalMode", "mixed");
        item.put("ktv", ktv);
        return item;
    }

    // ------------------------------------------------------------ 榜单

    private static final Map<String, Object[]> CHART_META = new HashMap<>();
    static {
        CHART_META.put("hot", new Object[]{26, "QQ 热歌榜"});
        CHART_META.put("new", new Object[]{27, "QQ 新歌榜"});
        CHART_META.put("surge", new Object[]{62, "QQ 飙升榜"});
        CHART_META.put("pop", new Object[]{4, "QQ 流行指数榜"});
        CHART_META.put("variety", new Object[]{67, "QQ 综艺新歌榜"});
    }

    public static JSONObject charts(String type) {
        String key = type == null || type.isEmpty() ? "hot" : type.trim().toLowerCase();
        Object[] meta = CHART_META.get(key);
        if (meta == null) meta = CHART_META.get("hot");
        int topId = (Integer) meta[0];
        String name = (String) meta[1];
        try {
            JSONArray items = loadQQChart(key, topId, 40);
            JSONObject out = MusicLibrary.ok("items", items);
            out.put("type", key);
            out.put("name", name);
            out.put("topId", topId);
            JSONArray charts = new JSONArray();
            for (Map.Entry<String, Object[]> e : CHART_META.entrySet()) {
                JSONObject c = new JSONObject();
                c.put("id", e.getKey());
                c.put("name", e.getValue()[1]);
                charts.put(c);
            }
            out.put("charts", charts);
            return out;
        } catch (Exception e) {
            MusicLog.count("music.chart", false);
            MusicLog.warn("music", "chart " + key + " failed: " + e.getMessage());
            JSONObject out = errResult("chart_failed", "榜单加载失败：" + e.getMessage());
            try { out.put("charts", new JSONArray()); } catch (Exception ignored) {}
            return out;
        }
    }

    private static JSONArray loadQQChart(String key, int topId, int limit) throws Exception {
        synchronized (CHART_CACHE) {
            Object[] cached = CHART_CACHE.get(key);
            if (cached != null && System.currentTimeMillis() - ((Number) cached[0]).longValue() < 10 * 60 * 1000L) {
                return (JSONArray) cached[1];
            }
        }
        String url = "https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg?platform=yqq&tpl=3&page=detail"
                + "&needNewCode=1&type=top&topid=" + topId + "&format=json";
        JSONObject root = new JSONObject(httpGet(url, "https://y.qq.com/", 6000));
        JSONArray songs = root.optJSONArray("songlist");
        JSONArray out = new JSONArray();
        if (songs != null) {
            for (int i = 0; i < songs.length() && out.length() < limit; i++) {
                JSONObject row = songs.optJSONObject(i);
                JSONObject d = row == null ? null : row.optJSONObject("data");
                if (d == null) continue;
                String mid = d.optString("songmid", "");
                if (mid.isEmpty()) continue;
                String mediaMid = d.optString("strMediaMid", mid);
                JSONArray ar = new JSONArray();
                JSONArray singers = d.optJSONArray("singer");
                if (singers != null) {
                    for (int j = 0; j < singers.length(); j++) {
                        JSONObject a = singers.optJSONObject(j);
                        if (a != null && !a.optString("name", "").isEmpty()) ar.put(a.optString("name", ""));
                    }
                }
                JSONObject extra = new JSONObject();
                extra.put("strMediaMid", mediaMid);
                extra.put("mediaMid", mediaMid);
                extra.put("albumMid", d.optString("albummid", ""));
                if (d.has("songid")) extra.put("songId", d.optLong("songid", 0));
                long dur = d.optLong("interval", 0) * 1000L;
                out.put(makeItem("tx", mid, d.optString("songname", d.optString("songorig", "未知歌曲")), ar,
                        d.optString("albumname", ""), "", dur, "", true,
                        "QQ 音乐 / 洛雪源", extra, "audio"));
            }
        }
        synchronized (CHART_CACHE) {
            CHART_CACHE.put(key, new Object[]{System.currentTimeMillis(), out});
        }
        MusicLog.count("music.chart", out.length() > 0);
        MusicLog.info("music", "chart " + key + " items=" + out.length());
        return out;
    }

    // ------------------------------------------------------------ HTTP

    private static JSONObject errResult(String code, String msg) {
        try {
            return MusicLibrary.err(code, msg);
        } catch (Exception e) {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", false);
                o.put("code", code);
                o.put("msg", msg);
            } catch (Exception ignored) {}
            return o;
        }
    }

    private static String httpGet(String url, String referer, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(Math.min(timeoutMs, 5000));
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", UA);
            if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : MusicLx.readText(in);
            if (code >= 400) throw new java.io.IOException("HTTP " + code);
            return text;
        } finally {
            c.disconnect();
        }
    }

    private static String trim(String s, int n) {
        if (s == null) return "";
        String r = s.replace('\r', ' ').replace('\n', ' ').trim();
        return r.length() > n ? r.substring(0, n) + "…" : r;
    }
}