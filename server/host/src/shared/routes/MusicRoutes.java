package routes;

import core.DataPaths;
import core.MusicBuiltin;
import core.MusicLibrary;
import core.MusicLog;
import core.MusicLx;
import core.MusicMuse;
import core.MusicOnline;
import org.json.JSONArray;
import org.json.JSONObject;
import platform.HttpExchange;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 音乐/洛雪源接口。所有路径都在 ApiServer 显式路由表注册，不能落到站点分派。
 */
public final class MusicRoutes {

    private MusicRoutes() {
    }

    public static void handle(HttpExchange ex) throws Exception {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        if ("OPTIONS".equalsIgnoreCase(method)) {
            Api.cors(ex);
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        try {
            if ("/api/music/sources".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) {
                    JSONObject out = MusicLibrary.ok("sources", MusicLibrary.sourcesOut());
                    out.put("runtime", runtimeInfo());
                    send(ex, out);
                } else if ("POST".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.addSource(Api.readJson(ex)));
                } else if ("DELETE".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.deleteSource(Api.q(ex, "id")));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/scan".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                JSONObject out = MusicLibrary.scanAll();
                MusicLog.count("music.scan", out.optBoolean("ok", false));
                MusicLog.info("music", "scan done tracks=" + out.optInt("tracks", 0)
                        + " errors=" + out.optInt("errors", 0) + " ms=" + out.optLong("elapsedMs", 0));
                send(ex, out);
                return;
            }
            if ("/api/music/tracks".equals(path)) {
                Map<String, String> q = Api.query(ex);
                JSONObject out = MusicLibrary.listTracks(
                        val(q, "q"), val(q, "source"), val(q, "kind"),
                        parseInt(val(q, "page"), 1), parseInt(val(q, "pageSize"), 60));
                send(ex, out);
                return;
            }
            if ("/api/music/track".equals(path)) {
                JSONObject t = MusicLibrary.findTrack(Api.q(ex, "id"));
                if (t == null) send(ex, MusicLibrary.err("track_missing", "曲目不存在"));
                else send(ex, MusicLibrary.ok("item", MusicLibrary.publicTrack(t)));
                return;
            }
            if ("/api/music/stream".equals(path)) {
                streamTrack(ex, Api.q(ex, "id"));
                return;
            }
            if ("/api/music/lyrics".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) {
                    send(ex, lyricsFor(Api.q(ex, "id")));
                } else if ("POST".equalsIgnoreCase(method)) {
                    JSONObject body = Api.readJson(ex);
                    MusicLibrary.saveLyricCache(body.optString("trackId", ""), body.optString("text", ""));
                    send(ex, MusicLibrary.ok("saved", true));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/favorites".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.ok("favorites", MusicLibrary.loadState().optJSONArray("favorites")));
                } else if ("POST".equalsIgnoreCase(method)) {
                    JSONObject b = Api.readJson(ex);
                    send(ex, MusicLibrary.toggleFavorite(b.optString("trackId", ""), true));
                } else if ("DELETE".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.toggleFavorite(Api.q(ex, "trackId"), false));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/history".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.ok("items", MusicLibrary.loadState().optJSONArray("history")));
                } else if ("POST".equalsIgnoreCase(method)) {
                    JSONObject b = Api.readJson(ex);
                    send(ex, MusicLibrary.addHistory(b.optString("trackId", ""), b.optLong("posMs", 0)));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/playlists".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.ok("playlists", MusicLibrary.loadState().optJSONArray("playlists")));
                } else if ("POST".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.playlists(Api.readJson(ex)));
                } else if ("DELETE".equalsIgnoreCase(method)) {
                    JSONObject b = new JSONObject();
                    b.put("action", "delete");
                    b.put("id", Api.q(ex, "id"));
                    send(ex, MusicLibrary.playlists(b));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/downloads".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.downloadsList());
                } else if ("POST".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.startDownload(Api.readJson(ex)));
                } else if ("DELETE".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.deleteDownload(Api.q(ex, "id")));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/downloads/file".equals(path)) {
                File f = MusicLibrary.resolveDownloadFile(Api.q(ex, "id"));
                if (f == null) send(ex, 404, MusicLibrary.err("not_found", "文件不存在"));
                else sendFile(ex, f, contentType(f.getName()));
                return;
            }
            if ("/api/music/lx/sources".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) {
                    JSONObject out = MusicLibrary.ok("sources", MusicLibrary.lxSourcesOut());
                    out.put("runtime", MusicLx.runtimeInfo());
                    send(ex, out);
                } else if ("POST".equalsIgnoreCase(method)) {
                    JSONObject body = Api.readJson(ex);
                    String action = body.optString("action", "").trim();
                    if ("toggle".equals(action) || "move".equals(action) || "rename".equals(action)) {
                        JSONObject res = MusicLibrary.updateLxSource(body);
                        send(ex, res);
                        return;
                    }
                    JSONObject saved = MusicLibrary.saveLxSource(body);
                    if (saved.optBoolean("ok", false)) {
                        JSONObject src = saved.optJSONObject("source");
                        String id = src == null ? "" : src.optString("id", "");
                        JSONObject ins = MusicLx.inspectSource(id);
                        saved.put("runtime", MusicLx.runtimeInfo());
                        saved.put("inspect", ins);
                        if (!ins.optBoolean("ok", false)) {
                            MusicLibrary.updateLxSourceStatus(id, true, new JSONArray(), "saved",
                                    ins.optString("msg", "校验失败"));
                        }
                        saved.put("source", MusicLibrary.lxSourcesOut());
                        MusicLog.info("lx", "source saved id=" + id + " name="
                                + (src == null ? "" : src.optString("name", ""))
                                + " inspect=" + ins.optBoolean("ok", false));
                    }
                    send(ex, saved);
                } else if ("DELETE".equalsIgnoreCase(method)) {
                    String id = Api.q(ex, "id");
                    JSONObject res = MusicLibrary.deleteLxSource(id);
                    MusicLog.info("lx", "source deleted id=" + id);
                    send(ex, res);
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/lx/test".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                JSONObject body = Api.readJson(ex);
                String id = body.optString("id", "").trim();
                if (id.isEmpty()) {
                    send(ex, MusicLibrary.err("miss_id", "缺少洛雪源 id"));
                    return;
                }
                JSONObject ins = MusicLx.inspectSource(id);
                JSONObject out = new JSONObject();
                out.put("ok", ins.optBoolean("ok", false));
                out.put("inspect", ins);
                if (!ins.optBoolean("ok", false)) out.put("msg", ins.optString("msg", "校验失败"));
                out.put("sources", MusicLibrary.lxSourcesOut());
                out.put("runtime", MusicLx.runtimeInfo());
                send(ex, out);
                return;
            }
            if ("/api/music/lx/fetch".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                JSONObject body = Api.readJson(ex);
                String url = body.optString("url", "").trim();
                JSONObject fetched = MusicLx.fetchRemoteScript(url);
                if (!fetched.optBoolean("ok", false)) {
                    send(ex, fetched);
                    return;
                }
                String name = body.optString("name", "").trim();
                if (name.isEmpty()) {
                    try {
                        URL u = new URL(url);
                        String p = u.getPath();
                        String fn = p.substring(p.lastIndexOf('/') + 1);
                        if (fn.endsWith(".js") || fn.endsWith(".mjs")) {
                            int dot = fn.lastIndexOf('.');
                            name = fn.substring(0, dot);
                        } else {
                            name = u.getHost() + " 远程源";
                        }
                    } catch (Exception ignored) {
                        name = "LX 远程源";
                    }
                }
                JSONObject saveBody = new JSONObject();
                saveBody.put("name", name);
                saveBody.put("script", fetched.optString("script", ""));
                saveBody.put("sourceUrl", url);
                JSONObject saved = MusicLibrary.saveLxSource(saveBody);
                JSONObject ins = new JSONObject();
                if (saved.optBoolean("ok", false)) {
                    JSONObject src = saved.optJSONObject("source");
                    String id = src == null ? "" : src.optString("id", "");
                    ins = MusicLx.inspectSource(id);
                    if (!ins.optBoolean("ok", false)) {
                        MusicLibrary.updateLxSourceStatus(id, true, new JSONArray(), "saved",
                                ins.optString("msg", "校验失败"));
                    }
                    MusicLog.info("lx", "source fetched url host ok id=" + id + " inspect=" + ins.optBoolean("ok", false));
                }
                saved.put("inspect", ins);
                saved.put("runtime", MusicLx.runtimeInfo());
                saved.put("sources", MusicLibrary.lxSourcesOut());
                saved.put("sourceUrl", url);
                send(ex, saved);
                return;
            }
            if ("/api/music/online/search".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                JSONObject body = Api.readJson(ex);
                String kw = body.optString("keyword", "").trim();
                if (kw.isEmpty()) kw = body.optString("kw", "").trim();
                if (kw.isEmpty()) {
                    send(ex, MusicLibrary.err("miss_keyword", "请输入搜索关键词"));
                    return;
                }
                send(ex, MusicOnline.searchAll(kw, true));
                return;
            }
            if ("/api/music/online/resolve".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                send(ex, MusicLx.resolve(Api.readJson(ex)));
                return;
            }
            if ("/api/music/online/meta".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                JSONObject body = Api.readJson(ex);
                send(ex, MusicBuiltin.meta(body.optString("platform", ""), body.optString("remoteId", ""),
                        body.optJSONObject("extra")));
                return;
            }
            if ("/api/music/resolvers".equals(path)) {
                if ("POST".equalsIgnoreCase(method)) {
                    send(ex, MusicBuiltin.updateConfig(Api.readJson(ex)));
                } else {
                    send(ex, MusicBuiltin.status());
                }
                return;
            }
            if ("/api/music/muse".equals(path)) {
                if ("POST".equalsIgnoreCase(method)) {
                    JSONObject body = Api.readJson(ex);
                    send(ex, MusicMuse.setEnabled(body.optBoolean("enabled", false)));
                } else {
                    send(ex, MusicMuse.status());
                }
                return;
            }
            if ("/api/music/diagnostics".equals(path)) {
                send(ex, diagnostics());
                return;
            }
            send(ex, 404, MusicLibrary.err("not_found", "unknown music endpoint"));
        } catch (Exception e) {
            System.out.println("[music] " + path + " error: " + e);
            MusicLog.error("music", path + " error: " + e.getMessage());
            send(ex, 500, MusicLibrary.err("internal", String.valueOf(e.getMessage())));
        }
    }

    private static void send(HttpExchange ex, JSONObject o) throws IOException {
        send(ex, 200, o);
    }

    private static void send(HttpExchange ex, int code, JSONObject o) throws IOException {
        Api.cors(ex);
        Api.sendJson(ex, code, o.toString());
    }

    private static String val(Map<String, String> q, String k) {
        String v = q.get(k);
        return v == null ? "" : v.trim();
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return def;
        }
    }

    private static void streamTrack(HttpExchange ex, String id) throws Exception {
        JSONObject t = MusicLibrary.findTrack(id);
        if (t == null) {
            send(ex, 404, MusicLibrary.err("track_missing", "曲目不存在"));
            return;
        }
        File f = MusicLibrary.resolveTrackFile(t);
        if (f == null || !f.isFile()) {
            send(ex, 404, MusicLibrary.err("track_missing", "文件不存在或不可访问"));
            return;
        }
        sendFile(ex, f, contentType(f.getName()));
    }

    private static String contentType(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".m4a") || n.endsWith(".aac")) return "audio/mp4";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".ogg") || n.endsWith(".opus")) return "audio/ogg";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".ts") || n.endsWith(".m2ts")) return "video/mp2t";
        if (n.endsWith(".lrc") || n.endsWith(".lrcx")) return "text/plain; charset=utf-8";
        return "application/octet-stream";
    }

    private static void sendFile(HttpExchange ex, File f, String mime) throws IOException {
        long total = f.length();
        var out = ex.getResponseHeaders();
        Api.cors(ex);
        out.set("Accept-Ranges", "bytes");
        out.set("Content-Type", mime);
        long start = 0;
        long end = total - 1;
        String range = ex.getRequestHeaders().getFirst("Range");
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            String spec = range.substring(6).split(",")[0].trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    String a = spec.substring(0, dash).trim();
                    String b = spec.substring(dash + 1).trim();
                    if (a.isEmpty()) {
                        long n = Long.parseLong(b);
                        start = Math.max(0, total - n);
                    } else {
                        start = Long.parseLong(a);
                        if (!b.isEmpty()) end = Math.min(Long.parseLong(b), total - 1);
                    }
                    if (start > end || start >= total) {
                        out.set("Content-Range", "bytes */" + total);
                        ex.sendResponseHeaders(416, -1);
                        ex.close();
                        return;
                    }
                    partial = true;
                } catch (NumberFormatException ignored) {
                    start = 0;
                    end = total - 1;
                    partial = false;
                }
            }
        }
        long len = end - start + 1;
        if (partial) out.set("Content-Range", "bytes " + start + "-" + end + "/" + total);
        try {
            ex.sendResponseHeaders(partial ? 206 : 200, len);
            OutputStream os = ex.getResponseBody();
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                raf.seek(start);
                byte[] buf = new byte[1 << 16];
                long left = len;
                while (left > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) break;
                    os.write(buf, 0, n);
                    left -= n;
                }
            }
            os.close();
        } catch (IOException ignored) {
            /* 播放器拖动会断开旧连接 */
        } finally {
            ex.close();
        }
    }

    private static JSONObject lyricsFor(String id) throws Exception {
        JSONObject t = MusicLibrary.findTrack(id);
        if (t == null) return MusicLibrary.err("track_missing", "曲目不存在");
        File cached = MusicLibrary.lyricCacheFile(id);
        if (cached.isFile()) {
            String text = new String(java.nio.file.Files.readAllBytes(cached.toPath()), StandardCharsets.UTF_8);
            return MusicLibrary.ok("text", text).put("source", "cache");
        }
        File local = MusicLibrary.resolveTrackLyricFile(t);
        if (local != null && local.isFile()) {
            String text = new String(java.nio.file.Files.readAllBytes(local.toPath()), StandardCharsets.UTF_8);
            return MusicLibrary.ok("text", text).put("source", "local");
        }
        return MusicLibrary.ok("text", "").put("source", "none");
    }

    // ------------------------------------------------------------ 运行时 / LX

    private static String policyString(String key) {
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

    private static String drpyBase() {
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

    private static String trimSlash(String s) {
        if (s == null) return "";
        String r = s.trim();
        while (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        return r;
    }

    private static JSONObject runtimeInfo() throws Exception {
        JSONObject o = new JSONObject();
        String base = drpyBase();
        o.put("nodeRuntime", !base.isEmpty());
        o.put("drpyBase", base);
        o.put("lxAvailable", !base.isEmpty());
        return o;
    }

    private static JSONObject lxCall(String sourceId, String action, JSONObject extra) throws Exception {
        JSONObject src = sourceId == null || sourceId.isEmpty()
                ? MusicLibrary.firstLxSource() : MusicLibrary.lxSourceRaw(sourceId);
        if (src == null) return MusicLibrary.err("lx_source_missing", "还没有导入可用的洛雪源");
        String base = drpyBase();
        if (base.isEmpty()) {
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
                c.setReadTimeout(12000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                c.setRequestProperty("X-DRPY-Api", URLEncoder.encode("lx:" + sid, "UTF-8"));
                c.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
                int code = c.getResponseCode();
                InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                String text = in == null ? "" : Api.read(in);
                if (code >= 400) {
                    return MusicLibrary.err("lx_runtime_unavailable", "drpy HTTP " + code + ": " + text);
                }
                JSONObject out = new JSONObject(text);
                if (!out.optBoolean("ok", false)) {
                    return MusicLibrary.err(out.optString("code", "lx_source_failed"),
                            out.optString("msg", "洛雪源调用失败"));
                }
                return out;
            } finally {
                c.disconnect();
            }
        } catch (java.net.SocketTimeoutException te) {
            return MusicLibrary.err("lx_source_failed", "洛雪源超时：" + te.getMessage());
        } catch (java.net.ConnectException ce) {
            return MusicLibrary.err("lx_runtime_unavailable",
                    "洛雪源需要 Node 运行时，但当前运行时不达；请检查 设置 → 本机插件");
        } catch (Exception e) {
            return MusicLibrary.err("lx_source_failed", String.valueOf(e.getMessage()));
        }
    }

    // ------------------------------------------------------------ 在线搜索/解析

    private static JSONObject onlineSearch(JSONObject body) throws Exception {
        String kw = body.optString("keyword", "").trim();
        if (kw.isEmpty()) kw = body.optString("kw", "").trim();
        if (kw.isEmpty()) return MusicLibrary.err("miss_keyword", "请输入搜索关键词");
        JSONArray items = new JSONArray();
        JSONArray errors = new JSONArray();
        int wy = searchNetEase(kw, items, errors);
        int it = searchITunes(kw, items, errors);
        JSONObject out = MusicLibrary.ok("items", items);
        out.put("netease", wy);
        out.put("itunes", it);
        out.put("errors", errors);
        System.out.println("[music] online search kw=" + kw + " netease=" + wy + " itunes=" + it
                + " errors=" + errors.length());
        return out;
    }

    private static String httpGet(String url, String referer, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(Math.min(timeoutMs, 5000));
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 MeowMusic/1.0");
            if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : Api.read(in);
            if (code >= 400) throw new IOException("HTTP " + code + ": " + text);
            return text;
        } finally {
            c.disconnect();
        }
    }

    private static int searchNetEase(String kw, JSONArray items, JSONArray errors) {
        try {
            String url = "https://music.163.com/api/search/get/web?s="
                    + URLEncoder.encode(kw, "UTF-8") + "&type=1&limit=20&offset=0";
            JSONObject root = new JSONObject(httpGet(url, "https://music.163.com/", 5000));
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
                if (artists != null) for (int j = 0; j < artists.length(); j++) {
                    JSONObject a = artists.optJSONObject(j);
                    if (a != null && !a.optString("name", "").isEmpty()) ar.put(a.optString("name", ""));
                }
                JSONObject al = s.optJSONObject("album");
                JSONObject item = new JSONObject();
                item.put("id", "wy:" + id);
                item.put("platform", "wy");
                item.put("remoteId", id);
                item.put("title", s.optString("name", "未知歌曲"));
                item.put("artists", ar);
                item.put("album", al == null ? "" : al.optString("name", ""));
                item.put("coverUrl", al == null ? "" : al.optString("picUrl", ""));
                item.put("durationMs", s.optLong("duration", 0));
                item.put("previewUrl", "");
                item.put("lxCapable", true);
                item.put("source", "wy");
                item.put("sourceLabel", "网易云 / 洛雪源");
                items.put(item);
                n++;
            }
            return n;
        } catch (Exception e) {
            errors.put("netease: " + e.getMessage());
            return 0;
        }
    }

    private static int searchITunes(String kw, JSONArray items, JSONArray errors) {
        try {
            String url = "https://itunes.apple.com/search?term=" + URLEncoder.encode(kw, "UTF-8")
                    + "&media=music&entity=song&limit=15&country=CN";
            JSONObject root = new JSONObject(httpGet(url, "", 5000));
            JSONArray results = root.optJSONArray("results");
            if (results == null) return 0;
            int n = 0;
            for (int i = 0; i < results.length() && n < 15; i++) {
                JSONObject s = results.optJSONObject(i);
                if (s == null) continue;
                String preview = s.optString("previewUrl", "");
                if (preview.isEmpty()) continue;
                String rid = String.valueOf(s.optLong("trackId", 0));
                JSONArray ar = new JSONArray();
                if (!s.optString("artistName", "").isEmpty()) ar.put(s.optString("artistName", ""));
                String art = s.optString("artworkUrl100", "");
                if (!art.isEmpty()) art = art.replace("100x100", "300x300");
                JSONObject item = new JSONObject();
                item.put("id", "itunes:" + rid);
                item.put("platform", "itunes");
                item.put("remoteId", rid);
                item.put("title", s.optString("trackName", "未知歌曲"));
                item.put("artists", ar);
                item.put("album", s.optString("collectionName", ""));
                item.put("coverUrl", art);
                item.put("durationMs", s.optLong("trackTimeMillis", 0));
                item.put("previewUrl", preview);
                item.put("lxCapable", false);
                item.put("source", "itunes");
                item.put("sourceLabel", "公开试听");
                items.put(item);
                n++;
            }
            return n;
        } catch (Exception e) {
            errors.put("itunes: " + e.getMessage());
            return 0;
        }
    }

    private static JSONObject onlineResolve(JSONObject body) throws Exception {
        String platform = body.optString("platform", "");
        String remoteId = body.optString("remoteId", "");
        String title = body.optString("title", "");
        String preview = body.optString("previewUrl", "");
        if ("itunes".equals(platform) && !preview.isEmpty()) {
            return MusicLibrary.ok("url", preview).put("platform", "itunes").put("lyric", "");
        }
        if ("wy".equals(platform)) {
            String sourceId = body.optString("lxSourceId", "");
            JSONObject src = sourceId.isEmpty() ? MusicLibrary.firstLxSource() : MusicLibrary.lxSourceRaw(sourceId);
            if (src == null) return MusicLibrary.err("lx_source_missing", "播放网易云曲目需要先导入洛雪源");
            JSONObject info = new JSONObject();
            JSONArray artists = body.optJSONArray("artists");
            String singer = "";
            if (artists != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < artists.length(); i++) {
                    if (sb.length() > 0) sb.append(" / ");
                    sb.append(artists.optString(i, ""));
                }
                singer = sb.toString();
            }
            JSONObject musicInfo = new JSONObject();
            try {
                musicInfo.put("songmid", remoteId);
                musicInfo.put("hash", remoteId);
                musicInfo.put("id", remoteId);
                musicInfo.put("name", title);
                musicInfo.put("singer", singer);
                musicInfo.put("albumName", body.optString("album", ""));
                musicInfo.put("source", "wy");
                musicInfo.put("songId", remoteId);
                info.put("type", "song");
                info.put("source", "wy");
                info.put("musicInfo", musicInfo);
            } catch (Exception ignored) {
            }
            JSONObject extra = new JSONObject();
            try {
                extra.put("source", "wy");
                extra.put("info", info);
                extra.put("quality", body.optString("quality", "standard"));
            } catch (Exception ignored) {
            }
            JSONObject r = lxCall(src.optString("id", ""), "musicUrl", extra);
            if (!r.optBoolean("ok", false)) return r;
            Object result = r.opt("result");
            String url = extractUrl(result);
            if (url.isEmpty()) {
                return MusicLibrary.err("lx_invalid_resolve", "洛雪源没有返回可用播放地址");
            }
            String lyric = "";
            JSONObject lr = lxCall(src.optString("id", ""), "lyric", extra);
            if (lr.optBoolean("ok", false)) {
                Object lres = lr.opt("result");
                lyric = extractLyric(lres);
                if (!lyric.isEmpty()) MusicLibrary.saveLyricCache("online-wy-" + remoteId, lyric);
            }
            JSONObject out = MusicLibrary.ok("url", url).put("platform", "wy");
            out.put("lyric", lyric);
            out.put("lxSourceId", src.optString("id", ""));
            return out;
        }
        return MusicLibrary.err("unsupported_platform", "不支持的平台：" + platform);
    }

    private static String extractUrl(Object result) {
        if (result == null || result == JSONObject.NULL) return "";
        if (result instanceof String) {
            String s = ((String) result).trim();
            if (s.startsWith("http://") || s.startsWith("https://")) return s;
            return "";
        }
        if (result instanceof JSONObject) {
            JSONObject o = (JSONObject) result;
            String u = o.optString("url", "");
            if (!u.isEmpty()) return u;
            String[] keys = new String[]{"playUrl", "src", "link"};
            for (String k : keys) {
                u = o.optString(k, "");
                if (!u.isEmpty()) return u;
            }
        }
        return "";
    }

    private static String extractLyric(Object result) {
        if (result == null || result == JSONObject.NULL) return "";
        if (result instanceof String) return (String) result;
        if (result instanceof JSONObject) {
            JSONObject o = (JSONObject) result;
            String[] keys = new String[]{"lyric", "lrc", "text"};
            for (String k : keys) {
                String v = o.optString(k, "");
                if (!v.isEmpty()) return v;
            }
        }
        return "";
    }

    private static JSONArray availableLxPlatforms(JSONArray sources) throws Exception {
        JSONArray out = new JSONArray();
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        for (int i = 0; i < sources.length(); i++) {
            JSONObject s = sources.optJSONObject(i);
            if (s == null || !s.optBoolean("enabled", true)) continue;
            JSONArray plats = s.optJSONArray("platforms");
            if (plats == null) continue;
            for (int j = 0; j < plats.length(); j++) {
                String p = plats.optString(j, "");
                if (!p.isEmpty()) set.add(p);
            }
        }
        for (String p : set) out.put(p);
        return out;
    }

    private static JSONObject diagnostics() throws Exception {
        JSONObject out = new JSONObject();
        try {
            JSONObject idx = new JSONObject();
            // loadIndex is private; read file directly for diagnostics
            String raw = DataPaths.read("music-index.json");
            JSONArray tracks = raw == null ? new JSONArray() : new JSONObject(raw).optJSONArray("tracks");
            if (tracks == null) tracks = new JSONArray();
            out.put("ok", true);
            out.put("trackCount", tracks.length());
            out.put("sources", MusicLibrary.sourcesOut().length());
            out.put("runtime", MusicLx.runtimeInfo());
            JSONArray lxSources = MusicLibrary.lxSourcesOut();
            int lxEnabled = 0;
            for (int i = 0; i < lxSources.length(); i++) {
                JSONObject s = lxSources.optJSONObject(i);
                if (s != null && s.optBoolean("enabled", true)) lxEnabled++;
            }
            out.put("lxSources", lxSources);
            out.put("lxEnabled", lxEnabled);
            out.put("lxAvailablePlatforms", availableLxPlatforms(lxSources));
            JSONObject snap = MusicLog.snapshot(12);
            out.put("metrics", snap.opt("metrics"));
            out.put("recentLogs", snap.opt("recentLogs"));
            out.put("state", new JSONObject()
                    .put("favorites", MusicLibrary.loadState().optJSONArray("favorites").length())
                    .put("playlists", MusicLibrary.loadState().optJSONArray("playlists").length())
                    .put("downloads", MusicLibrary.loadState().optJSONArray("downloads").length()));
            out.put("dataRoot", DataPaths.root().toAbsolutePath().toString());
        } catch (Exception e) {
            out.put("ok", false);
            out.put("msg", String.valueOf(e.getMessage()));
        }
        return out;
    }
}