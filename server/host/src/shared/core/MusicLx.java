package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 洛雪（LX）源与内置 B 站引擎的宿主侧调用封装。
 *
 * <p>协议对齐 `lx-music-desktop`：宿主 POST drpy `/lx/run`，body 带脚本与
 * `{source, action, info}`；多源按启用顺序回退，显式指定 `lxSourceId` 时只试该源。
 * 所有失败都转成结构化 `{ok:false,code,msg}`，并写 LogBuffer（tag=lx），不泄漏完整签名 URL。
 */
public final class MusicLx {

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 MeowMusic/1.0";

    private MusicLx() {
    }

    // ------------------------------------------------------------ 运行时

    public static String policyString(String key) {
        try {
            String raw = DataPaths.read("policy.json");
            if (raw == null || raw.trim().isEmpty()) return "";
            return new JSONObject(raw).optString(key, "").trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean isQuickJsAddr(String base) {
        if (base == null) return false;
        if ("quickjs".equalsIgnoreCase(policyString("jsRuntimeKind"))) return true;
        try {
            URL u = new URL(base);
            int port = u.getPort();
            return port >= 19381 && port <= 19389;
        } catch (Exception e) {
            return false;
        }
    }

    public static String trimSlash(String s) {
        if (s == null) return "";
        String r = s.trim();
        while (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        return r;
    }

    public static String drpyBase() {
        String p = policyString("drpyRuntimeAddr");
        if (!p.isEmpty() && !p.startsWith("http://127.0.0.1:") && !p.startsWith("http://localhost:")) {
            return trimSlash(p);
        }
        try {
            String raw = DataPaths.read("drpy-runtime.json");
            if (raw != null && !raw.trim().isEmpty()) {
                String live = new JSONObject(raw).optString("addr", "").trim();
                if (!live.isEmpty()) return trimSlash(live);
            }
        } catch (Exception ignored) {
        }
        if (!p.isEmpty()) return trimSlash(p);
        String env = System.getenv().getOrDefault("MEOW_DRPY_RUNTIME", "").trim();
        if (!env.isEmpty()) return trimSlash(env);
        String js = policyString("jsRuntime");
        if (js.isEmpty()) js = System.getenv().getOrDefault("MEOW_JS_RUNTIME", "").trim();
        js = trimSlash(js);
        if (!js.isEmpty() && !isQuickJsAddr(js)) return js;
        return "";
    }

    public static JSONObject runtimeInfo() throws Exception {
        JSONObject o = new JSONObject();
        String base = drpyBase();
        o.put("nodeRuntime", !base.isEmpty());
        o.put("drpyBase", base);
        o.put("lxAvailable", !base.isEmpty());
        return o;
    }

    // ------------------------------------------------------------ LX 调用

    public static JSONObject lxCall(String sourceId, String action, JSONObject extra) throws Exception {
        long t0 = System.currentTimeMillis();
        JSONObject src = (sourceId == null || sourceId.isEmpty())
                ? MusicLibrary.firstLxSource()
                : MusicLibrary.lxSourceById(sourceId, true);
        if (src == null) {
            MusicLog.count("lx.call", false);
            return MusicLibrary.err("lx_source_missing", "还没有导入可用的洛雪源");
        }
        String base = drpyBase();
        if (base.isEmpty()) {
            MusicLog.count("lx.call", false);
            return MusicLibrary.err("lx_runtime_unavailable",
                    "洛雪源需要 Node 运行时：请到 设置 → 本机插件 安装并启动 Node 运行时");
        }
        String sid = src.optString("id", "");
        String script = src.optString("script", "");
        JSONObject body = new JSONObject();
        try {
            body.put("script", script);
            body.put("action", action);
            body.put("sourceId", sid);
            body.put("name", src.optString("name", ""));
            if (extra != null) {
                java.util.Iterator<String> it = extra.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    body.put(k, extra.opt(k));
                }
            }
            URL url = new URL(base + "/lx/run");
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            try {
                c.setRequestMethod("POST");
                c.setConnectTimeout(3000);
                c.setReadTimeout(14000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                c.setRequestProperty("X-DRPY-Api", URLEncoder.encode("lx:" + sid, "UTF-8"));
                c.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
                int code = c.getResponseCode();
                InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                String text = in == null ? "" : readText(in);
                if (code >= 400) {
                    MusicLog.count("lx.call", false);
                    MusicLog.warn("lx", "source=" + sid + " action=" + action + " HTTP " + code);
                    return MusicLibrary.err("lx_runtime_unavailable", "drpy HTTP " + code + ": " + trim(text, 160));
                }
                JSONObject out = new JSONObject(text);
                long ms = System.currentTimeMillis() - t0;
                boolean ok = out.optBoolean("ok", false);
                MusicLog.count("lx.call", ok);
                if (!ok) {
                    MusicLog.warn("lx", "source=" + sid + " action=" + action + " failed code="
                            + out.optString("code", "") + " msg=" + trim(out.optString("msg", ""), 140) + " ms=" + ms);
                    return MusicLibrary.err(out.optString("code", "lx_source_failed"),
                            out.optString("msg", "洛雪源调用失败"));
                }
                MusicLog.info("lx", "source=" + sid + " action=" + action + " ok ms=" + ms);
                return out;
            } finally {
                c.disconnect();
            }
        } catch (java.net.SocketTimeoutException te) {
            MusicLog.count("lx.call", false);
            MusicLog.warn("lx", "source=" + sid + " action=" + action + " timeout");
            return MusicLibrary.err("lx_source_failed", "洛雪源超时：" + te.getMessage());
        } catch (java.net.ConnectException ce) {
            MusicLog.count("lx.call", false);
            MusicLog.warn("lx", "source=" + sid + " action=" + action + " connect failed");
            return MusicLibrary.err("lx_runtime_unavailable",
                    "洛雪源需要 Node 运行时，但当前运行时不达；请检查 设置 → 本机插件");
        } catch (Exception e) {
            MusicLog.count("lx.call", false);
            MusicLog.error("lx", "source=" + sid + " action=" + action + " error: " + e.getMessage());
            return MusicLibrary.err("lx_source_failed", String.valueOf(e.getMessage()));
        }
    }

    public static JSONObject inspectSource(String sourceId) throws Exception {
        JSONObject r = lxCall(sourceId, "inspect", new JSONObject());
        if (r.optBoolean("ok", false)) {
            JSONArray plats = r.optJSONArray("platforms");
            MusicLibrary.updateLxSourceStatus(sourceId, true,
                    plats == null ? new JSONArray() : plats, "ready", "");
        } else {
            JSONObject src = MusicLibrary.lxSourceById(sourceId, true);
            boolean enabled = src == null || src.optBoolean("enabled", true);
            MusicLibrary.updateLxSourceStatus(sourceId, enabled, null, "error",
                    r.optString("msg", "校验失败"));
        }
        return r;
    }

    private static JSONObject buildMusicInfo(JSONObject body) throws Exception {
        String platform = body.optString("platform", "");
        String remoteId = body.optString("remoteId", "");
        String title = body.optString("title", "");
        String album = body.optString("album", "");
        JSONArray artists = body.optJSONArray("artists");
        StringBuilder sb = new StringBuilder();
        if (artists != null) {
            for (int i = 0; i < artists.length(); i++) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(artists.optString(i, ""));
            }
        }
        String singer = sb.toString();
        JSONObject extra = body.optJSONObject("extra");
        if (extra == null) extra = new JSONObject();
        JSONObject m = new JSONObject();
        m.put("songmid", remoteId);
        m.put("id", remoteId);
        m.put("songId", remoteId);
        m.put("name", title);
        m.put("singer", singer);
        m.put("albumName", album);
        m.put("source", platform);
        if ("tx".equals(platform)) {
            String mediaMid = extra.optString("strMediaMid", extra.optString("mediaMid", remoteId));
            m.put("strMediaMid", mediaMid);
            m.put("albumMid", extra.optString("albumMid", ""));
            if (extra.has("songId")) m.put("id", extra.optLong("songId", 0));
        } else if ("kg".equals(platform)) {
            m.put("hash", extra.optString("hash", remoteId));
            m.put("audioId", extra.optString("audioId", remoteId));
        } else if ("mg".equals(platform)) {
            m.put("copyrightId", extra.optString("copyrightId", remoteId));
        }
        return m;
    }

    private static JSONObject buildRequestInfo(JSONObject body) throws Exception {
        String platform = body.optString("platform", "");
        JSONObject info = new JSONObject();
        info.put("type", "song");
        info.put("source", platform);
        info.put("musicInfo", buildMusicInfo(body));
        return info;
    }

    /**
     * 在线曲目解析：按平台信息构建 LX musicInfo；多源顺序回退；解析成功附带歌词。
     */
    public static JSONObject resolve(JSONObject body) throws Exception {
        String platform = body.optString("platform", "");
        String remoteId = body.optString("remoteId", "");
        String preview = body.optString("previewUrl", "");
        if (platform.isEmpty() || remoteId.isEmpty() && preview.isEmpty()) {
            return MusicLibrary.err("bad_request", "缺少 platform 或 remoteId");
        }
        if ("itunes".equals(platform) && !preview.isEmpty()) {
            return MusicLibrary.ok("url", preview).put("platform", "itunes").put("lyric", "");
        }
        if ("bili".equals(platform)) {
            return biliPlay(remoteId);
        }
        if (!("wy".equals(platform) || "tx".equals(platform) || "kg".equals(platform)
                || "kw".equals(platform) || "mg".equals(platform) || "xm".equals(platform))) {
            return MusicLibrary.err("unsupported_platform", "不支持的平台：" + platform);
        }
        JSONArray candidates = new JSONArray();
        String explicit = body.optString("lxSourceId", "").trim();
        if (!explicit.isEmpty()) {
            JSONObject one = MusicLibrary.lxSourceById(explicit, false);
            if (one == null) return MusicLibrary.err("lx_source_missing", "指定的洛雪源不存在或已停用");
            candidates.put(one);
        } else {
            JSONArray enabled = MusicLibrary.enabledLxSources();
            boolean anyEnabled = enabled.length() > 0;
            boolean anyPlatform = false;
            for (int i = 0; i < enabled.length(); i++) {
                JSONObject s = enabled.optJSONObject(i);
                if (s == null) continue;
                JSONArray plats = s.optJSONArray("platforms");
                if (plats != null && plats.length() > 0) {
                    boolean has = false;
                    for (int j = 0; j < plats.length(); j++) {
                        if (platform.equals(plats.optString(j, ""))) {
                            has = true;
                            break;
                        }
                    }
                    if (!has) continue;
                    anyPlatform = true;
                }
                candidates.put(s);
            }
            if (!anyEnabled) return MusicLibrary.err("lx_source_missing", "播放网易云/QQ/酷狗曲目需要先导入并启用洛雪源");
            if (candidates.length() == 0 && anyPlatform == false) {
                // 所有源都声明了平台但不包含当前平台
                return MusicLibrary.err("lx_platform_unsupported",
                        "当前洛雪源不支持 " + platformLabel(platform) + "，请导入支持该平台的源");
            }
        }
        JSONObject info = buildRequestInfo(body);
        JSONObject extra = new JSONObject();
        extra.put("source", platform);
        extra.put("info", info);
        extra.put("quality", body.optString("quality", "standard"));
        JSONArray attempts = new JSONArray();
        for (int i = 0; i < candidates.length(); i++) {
            JSONObject s = candidates.optJSONObject(i);
            if (s == null) continue;
            String sid = s.optString("id", "");
            long t0 = System.currentTimeMillis();
            JSONObject r = lxCall(sid, "musicUrl", extra);
            if (r.optBoolean("ok", false)) {
                String url = extractUrl(r.opt("result"));
                if (url.isEmpty()) {
                    attempts.put(sid + ": 返回地址为空");
                    continue;
                }
                String lyric = "";
                JSONObject lr = lxCall(sid, "lyric", extra);
                if (lr.optBoolean("ok", false)) {
                    lyric = extractLyric(lr.opt("result"));
                    if (!lyric.isEmpty()) MusicLibrary.saveLyricCache("online-" + platform + "-" + remoteId, lyric);
                }
                JSONObject out = MusicLibrary.ok("url", url).put("platform", platform);
                out.put("lyric", lyric);
                out.put("lxSourceId", sid);
                out.put("lxSourceName", s.optString("name", ""));
                out.put("attempts", attempts);
                out.put("elapsedMs", System.currentTimeMillis() - t0);
                MusicLog.info("music", "resolve ok platform=" + platform + " id=" + remoteId
                        + " source=" + sid + " ms=" + (System.currentTimeMillis() - t0));
                MusicLog.count("music.resolve", true);
                return out;
            }
            attempts.put(sid + ": " + trim(r.optString("msg", "解析失败"), 100));
        }
        MusicLog.count("music.resolve", false);
        String msg = attempts.length() > 0 ? "所有洛雪源解析失败：" + attempts.join("; ") : "没有可用的洛雪源";
        MusicLog.warn("music", "resolve failed platform=" + platform + " id=" + remoteId + " " + trim(msg, 200));
        JSONObject out = MusicLibrary.err("lx_source_failed", msg);
        out.put("attempts", attempts);
        return out;
    }

    public static String platformLabel(String p) {
        if ("wy".equals(p)) return "网易云";
        if ("tx".equals(p)) return "QQ 音乐";
        if ("kg".equals(p)) return "酷狗";
        if ("kw".equals(p)) return "酷我";
        if ("mg".equals(p)) return "咪咕";
        if ("bili".equals(p)) return "B站视频";
        return p;
    }

    public static String extractUrl(Object result) {
        if (result == null || result == JSONObject.NULL) return "";
        if (result instanceof String) {
            String s = ((String) result).trim();
            return (s.startsWith("http://") || s.startsWith("https://")) ? s : "";
        }
        if (result instanceof JSONObject) {
            JSONObject o = (JSONObject) result;
            String[] keys = new String[]{"url", "playUrl", "src", "link", "musicUrl"};
            for (String k : keys) {
                String u = o.optString(k, "");
                if (u.startsWith("http://") || u.startsWith("https://")) return u;
            }
            JSONObject data = o.optJSONObject("data");
            if (data != null) return extractUrl(data);
        }
        return "";
    }

    public static String extractLyric(Object result) {
        if (result == null || result == JSONObject.NULL) return "";
        if (result instanceof String) return (String) result;
        if (result instanceof JSONObject) {
            JSONObject o = (JSONObject) result;
            String[] keys = new String[]{"lyric", "lrc", "text"};
            for (String k : keys) {
                String v = o.optString(k, "");
                if (!v.isEmpty()) return v;
            }
            JSONObject data = o.optJSONObject("data");
            if (data != null) return extractLyric(data);
        }
        return "";
    }

    // ------------------------------------------------------------ B 站视频（KTV MV 资源）

    private static JSONObject biliCall(String action, JSONObject body) throws Exception {
        long t0 = System.currentTimeMillis();
        String base = drpyBase();
        if (base.isEmpty()) {
            return MusicLibrary.err("bili_runtime_unavailable", "B站视频需要 Node 运行时（设置 → 本机插件）");
        }
        URL url = new URL(base + "/bili/" + action);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(4000);
            c.setReadTimeout(15000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("X-DRPY-Api", "bili:bili");
            c.getOutputStream().write((body == null ? "{}" : body.toString()).getBytes(StandardCharsets.UTF_8));
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : readText(in);
            if (code >= 400) {
                MusicLog.count("bili.call", false);
                return MusicLibrary.err("bili_failed", "B站引擎 HTTP " + code + ": " + trim(text, 140));
            }
            JSONObject out = new JSONObject(text);
            long ms = System.currentTimeMillis() - t0;
            if (out.has("code") && out.optInt("code", 0) < 0) {
                MusicLog.count("bili.call", false);
                return MusicLibrary.err("bili_failed", out.optString("msg", "B站接口失败"));
            }
            MusicLog.count("bili.call", true);
            MusicLog.info("music", "bili " + action + " ok ms=" + ms);
            return out;
        } catch (Exception e) {
            MusicLog.count("bili.call", false);
            MusicLog.warn("music", "bili " + action + " failed: " + e.getMessage());
            return MusicLibrary.err("bili_failed", String.valueOf(e.getMessage()));
        } finally {
            c.disconnect();
        }
    }

    public static JSONArray biliSearch(String keyword, int limit) {
        JSONArray out = new JSONArray();
        try {
            JSONObject body = new JSONObject();
            body.put("wd", keyword);
            body.put("page", 1);
            JSONObject r = biliCall("search", body);
            if (!r.optBoolean("ok", true)) return out;
            JSONArray list = r.optJSONArray("list");
            if (list == null) return out;
            int max = Math.max(1, Math.min(limit, 20));
            for (int i = 0; i < list.length() && out.length() < max; i++) {
                JSONObject v = list.optJSONObject(i);
                if (v == null) continue;
                String bvid = v.optString("vod_id", "").trim();
                if (bvid.isEmpty()) continue;
                String name = v.optString("vod_name", "B站视频");
                JSONArray artists = new JSONArray();
                String actor = v.optString("vod_actor", "");
                if (!actor.isEmpty()) artists.put(actor);
                long durMs = parseDurationMs(v.optString("vod_remarks", ""));
                JSONObject item = new JSONObject();
                item.put("id", "bili:" + bvid);
                item.put("platform", "bili");
                item.put("remoteId", bvid);
                item.put("title", name);
                item.put("artists", artists);
                item.put("album", "");
                item.put("coverUrl", v.optString("vod_pic", ""));
                item.put("durationMs", durMs);
                item.put("mediaKind", "mv");
                item.put("source", "bili");
                item.put("sourceLabel", "B站视频");
                item.put("lxCapable", false);
                JSONObject extra = new JSONObject();
                extra.put("bvid", bvid);
                extra.put("remarks", v.optString("vod_remarks", ""));
                item.put("extra", extra);
                JSONObject ktv = new JSONObject();
                ktv.put("mediaKind", "mv");
                ktv.put("vocalMode", "mixed");
                item.put("ktv", ktv);
                out.put(item);
            }
        } catch (Exception e) {
            MusicLog.warn("music", "bili search normalize failed: " + e.getMessage());
        }
        return out;
    }

    private static long parseDurationMs(String remarks) {
        if (remarks == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,2}:\\d{2}(?::\\d{2})?)").matcher(remarks);
        if (!m.find()) return 0;
        String[] p = m.group(1).split(":");
        long s = 0;
        for (String x : p) {
            try {
                s = s * 60 + Long.parseLong(x);
            } catch (Exception ignored) {
            }
        }
        return s * 1000;
    }

    public static JSONObject biliPlay(String bvid) throws Exception {
        if (bvid == null || bvid.trim().isEmpty()) return MusicLibrary.err("miss_bvid", "缺少视频 bvid");
        JSONObject body = new JSONObject();
        body.put("id", bvid.trim());
        JSONObject r = biliCall("play", body);
        if (!r.optBoolean("ok", true)) return r;
        String url = r.optString("url", "");
        if (url.isEmpty()) return MusicLibrary.err("bili_no_url", "B站没有返回可用视频流");
        String format = r.optString("format", "application/dash+xml");
        String isDash = (format.contains("dash") || url.contains("type=mpd")) ? "dash" : "";
        JSONObject out = MusicLibrary.ok("url", url);
        out.put("platform", "bili");
        out.put("format", isDash);
        out.put("mime", format);
        out.put("lyric", "");
        if (r.has("width")) out.put("width", r.optInt("width", 0));
        if (r.has("height")) out.put("height", r.optInt("height", 0));
        return out;
    }

    // ------------------------------------------------------------ 远程脚本导入

    /** 拉取远程 LX 脚本：仅公网 http(s)，拒绝回环/内网与重定向到内网，上限 2MB。 */
    public static JSONObject fetchRemoteScript(String rawUrl) throws Exception {
        try {
            if (rawUrl == null || rawUrl.trim().isEmpty()) return MusicLibrary.err("miss_url", "请填写 LX 源脚本 URL");
            String current = rawUrl.trim();
            for (int hop = 0; hop < 4; hop++) {
                URL u = new URL(current);
                if (!"http".equalsIgnoreCase(u.getProtocol()) && !"https".equalsIgnoreCase(u.getProtocol())) {
                    return MusicLibrary.err("bad_url", "只支持 http/https 链接");
                }
                if (isPrivateTarget(u)) {
                    return MusicLibrary.err("bad_url", "不允许拉取本机或内网地址");
                }
                HttpURLConnection c = (HttpURLConnection) u.openConnection();
                try {
                    c.setInstanceFollowRedirects(false);
                    c.setConnectTimeout(5000);
                    c.setReadTimeout(10000);
                    c.setRequestProperty("User-Agent", UA);
                    int code = c.getResponseCode();
                    if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                        current = new URL(u, c.getHeaderField("Location")).toString();
                        continue;
                    }
                    if (code < 200 || code >= 300) {
                        return MusicLibrary.err("fetch_failed", "拉取脚本失败：HTTP " + code);
                    }
                    InputStream in = c.getInputStream();
                    try {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                            if (bos.size() > 2 * 1024 * 1024) {
                                return MusicLibrary.err("script_too_large", "LX 源脚本超过 2MB 上限");
                            }
                        }
                        String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                        if (text.trim().isEmpty()) return MusicLibrary.err("empty_script", "拉取到的脚本为空");
                        return MusicLibrary.ok("script", text);
                    } finally {
                        try { in.close(); } catch (Exception ignored) {}
                    }
                } finally {
                    c.disconnect();
                }
            }
            return MusicLibrary.err("too_many_redirects", "重定向次数过多");
        } catch (Exception e) {
            MusicLog.warn("lx", "fetch remote script failed: " + e.getMessage());
            return MusicLibrary.err("fetch_failed", "拉取脚本失败：" + e.getMessage());
        }
    }

    private static boolean isPrivateTarget(URL u) {
        String host = u.getHost();
        if (host == null) return true;
        String h = host.toLowerCase(Locale.ROOT).replace("[", "").replace("]", "");
        if (h.equals("localhost") || h.endsWith(".localhost") || h.equals("0.0.0.0") || h.equals("::1")) return true;
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            for (InetAddress a : addrs) {
                if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isSiteLocalAddress()
                        || a.isLinkLocalAddress() || a.isMulticastAddress()) return true;
            }
        } catch (Exception e) {
            return true;
        }
        return false;
    }

    public static String readText(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        String r = s.replace('\r', ' ').replace('\n', ' ').trim();
        return r.length() > max ? r.substring(0, max) + "…" : r;
    }
}