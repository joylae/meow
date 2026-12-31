package routes;

import core.DataPaths;
import core.GitAccel;
import core.MusicAccounts;
import core.MusicBuiltin;
import core.MusicLibrary;
import core.MusicLog;
import core.MusicLx;
import core.MusicMuse;
import core.MusicOnline;
import core.ResolverHealth;
import org.json.JSONArray;
import org.json.JSONObject;
import platform.Headers;
import platform.HttpExchange;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 音乐/洛雪源接口。所有路径都在 ApiServer 显式路由表注册，不能落到站点分派。
 */
public final class MusicRoutes {

    private MusicRoutes() {
    }

    public static void handle(HttpExchange ex) throws Exception {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        // 音响端（尤其小爱 LX06）对没有文件扩展名的 URL 可能“接受成功但不发声”；
        // 局域网推流地址用 /api/music/stream/<name>.mp3 形态，内部归一化回原端点。
        if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)) {
            if (path.startsWith("/api/music/stream/")) path = "/api/music/stream";
        }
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
                    out.put("runtime", MusicLx.runtimeInfo());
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
            if ("/api/music/library-libs".equals(path)) {
                send(ex, MusicLibrary.libraryLibs());
                return;
            }
            if ("/api/music/cover".equals(path)) {
                coverTrack(ex, Api.q(ex, "id"));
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
                        val(q, "artist"), val(q, "album"), val(q, "sort"),
                        parseInt(val(q, "page"), 1), parseInt(val(q, "pageSize"), 60));
                send(ex, out);
                return;
            }
            if ("/api/music/library/groups".equals(path)) {
                send(ex, MusicLibrary.groups(Api.q(ex, "by")));
                return;
            }
            if ("/api/music/library/health".equals(path)) {
                send(ex, MusicLibrary.libraryHealth());
                return;
            }
            if ("/api/music/library/cleanup".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                JSONObject out = MusicLibrary.cleanupLibrary(Api.readJson(ex));
                if (out.optBoolean("ok", false)) MusicLog.info("music", "library cleanup removed=" + out.optInt("removed", 0));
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
            if ("/api/music/playlists/export".equals(path)) {
                send(ex, MusicLibrary.exportPlaylist(Api.q(ex, "id"), Api.q(ex, "format")));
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
            if ("/api/music/accounts".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) {
                    send(ex, MusicAccounts.status());
                } else if ("POST".equalsIgnoreCase(method)) {
                    send(ex, MusicAccounts.action(Api.readJson(ex)));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/accounts/playlists".equals(path)) {
                String platform = Api.q(ex, "platform");
                if ("POST".equalsIgnoreCase(method)) {
                    try {
                        JSONObject body = Api.readJson(ex);
                        if (body.optString("platform", "").trim().length() > 0) platform = body.optString("platform", "");
                    } catch (Exception ignored) {
                    }
                }
                send(ex, MusicAccounts.userPlaylists(platform));
                return;
            }
            if ("/api/music/accounts/sync".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                send(ex, MusicAccounts.sync(Api.readJson(ex)));
                return;
            }
            if ("/api/music/downloads".equals(path)) {
                if ("GET".equalsIgnoreCase(method)) send(ex, MusicLibrary.downloadsList());
                else if ("POST".equalsIgnoreCase(method)) {
                    JSONObject b = Api.readJson(ex);
                    String action = b.optString("action", "").trim();
                    if (b.optJSONArray("items") != null) send(ex, MusicLibrary.startBatchDownloads(b));
                    else if ("pause".equals(action)) send(ex, MusicLibrary.pauseDownload(b.optString("id", "")));
                    else if ("resume".equals(action) || "retry".equals(action)) send(ex, MusicLibrary.resumeDownload(b.optString("id", "")));
                    else if ("cancel".equals(action)) send(ex, MusicLibrary.cancelDownload(b.optString("id", "")));
                    else send(ex, MusicLibrary.startDownload(b));
                } else if ("DELETE".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.deleteDownload(Api.q(ex, "id")));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if ("/api/music/downloads/quota".equals(path)) {
                if ("POST".equalsIgnoreCase(method)) send(ex, MusicLibrary.setDownloadQuota(Api.readJson(ex)));
                else send(ex, MusicLibrary.downloadsList());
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
                String url = MusicLx.normalizeScriptUrl(body.optString("url", "").trim());
                List<String> proxies = (body.has("proxies") && !body.isNull("proxies"))
                        ? GitAccel.proxiesFromJson(body) : null;
                JSONObject fetched = MusicLx.fetchRemoteScript(url, proxies);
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
            if ("/api/music/online/charts".equals(path)) {
                String type = Api.q(ex, "type");
                if ("POST".equalsIgnoreCase(method)) {
                    try {
                        JSONObject body = Api.readJson(ex);
                        if (body.optString("type", "").trim().length() > 0) type = body.optString("type", "");
                    } catch (Exception ignored) {
                    }
                }
                send(ex, MusicOnline.charts(type));
                return;
            }
            if ("/api/music/online/resolve".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                JSONObject body = Api.readJson(ex);
                String offline = MusicLibrary.offlineDownloadUrl(body.optString("id", body.optString("trackId", "")));
                if (!offline.isEmpty()) {
                    JSONObject out = MusicLibrary.ok("url", offline);
                    out.put("resolvedBy", "本地下载");
                    out.put("platform", body.optString("platform", ""));
                    out.put("lyric", "");
                    out.put("coverUrl", "");
                    send(ex, out);
                    return;
                }
                send(ex, MusicLx.resolve(body));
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
                    JSONObject out = MusicBuiltin.status();
                    out.put("health", ResolverHealth.snapshot());
                    send(ex, out);
                }
                return;
            }
            if ("/api/music/recommend".equals(path)) {
                send(ex, musicRecommend());
                return;
            }
            if ("/api/music/comments".equals(path)) {
                send(ex, musicComments(Api.q(ex, "platform"), Api.q(ex, "remoteId")));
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

    private static void coverTrack(HttpExchange ex, String id) throws Exception {
        JSONObject t = MusicLibrary.findTrack(id);
        if (t == null) {
            send(ex, 404, MusicLibrary.err("track_missing", "曲目不存在"));
            return;
        }
        JSONObject libTarget = MusicLibrary.libraryCoverTarget(t);
        if (libTarget != null) {
            LibraryRoutes.handleLibraryStream(ex, libTarget.optString("libId", ""), libTarget.optString("path", ""));
            return;
        }
        String rel = t.optString("coverRelPath", "");
        if (rel.isEmpty()) {
            send(ex, 404, MusicLibrary.err("cover_missing", "封面不存在"));
            return;
        }
        JSONObject src = MusicLibrary.findSource(t.optString("sourceId", ""));
        if (src == null) {
            send(ex, 404, MusicLibrary.err("cover_missing", "封面不存在"));
            return;
        }
        File f;
        try {
            File root = new File(src.optString("path", ""));
            File cand = new File(root, rel.replace('/', File.separatorChar));
            String rc = root.getCanonicalPath();
            String fc = cand.getCanonicalPath();
            if (!fc.startsWith(rc + File.separator)) throw new Exception("out of root");
            f = cand.isFile() ? cand : null;
        } catch (Exception e) {
            f = null;
        }
        if (f == null) {
            send(ex, 404, MusicLibrary.err("cover_missing", "封面不存在"));
            return;
        }
        String mime = f.getName().toLowerCase().endsWith(".png") ? "image/png" : "image/jpeg";
        sendFile(ex, f, mime);
    }

    private static void streamTrack(HttpExchange ex, String id) throws Exception {
        JSONObject t = MusicLibrary.findTrack(id);
        if (t == null) {
            send(ex, 404, MusicLibrary.err("track_missing", "曲目不存在"));
            return;
        }
        JSONObject libTarget = MusicLibrary.libraryStreamTarget(t);
        if (libTarget != null) {
            LibraryRoutes.handleLibraryStream(ex, libTarget.optString("libId", ""), libTarget.optString("path", ""));
            return;
        }
        File offline = MusicLibrary.resolveOfflineCache(t);
        if (offline != null && offline.isFile()) {
            sendFile(ex, offline, contentType(offline.getName()));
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
        Headers out = ex.getResponseHeaders();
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
        String text = MusicLibrary.readTrackLyric(t);
        return MusicLibrary.ok("text", text).put("source", text == null || text.isEmpty() ? "none" : "local");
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

    private static JSONObject RECOMMEND_CACHE;
    private static long RECOMMEND_AT;

    /** 根据本机收藏/历史里的歌手生成简单在线推荐（缓存 5 分钟）。 */
    private static synchronized JSONObject musicRecommend() throws Exception {
        if (RECOMMEND_CACHE != null && System.currentTimeMillis() - RECOMMEND_AT < 5 * 60 * 1000L) {
            return RECOMMEND_CACHE;
        }
        JSONObject state = MusicLibrary.loadState();
        JSONArray fav = state.optJSONArray("favorites");
        JSONArray hist = state.optJSONArray("history");
        Map<String, Integer> artistScore = new HashMap<>();
        if (fav != null) {
            for (int i = 0; i < fav.length(); i++) {
                JSONObject t = MusicLibrary.findTrack(fav.optString(i, ""));
                addArtistScore(artistScore, t, 3);
            }
        }
        if (hist != null) {
            for (int i = 0; i < Math.min(hist.length(), 30); i++) {
                JSONObject h = hist.optJSONObject(i);
                if (h == null) continue;
                JSONObject t = MusicLibrary.findTrack(h.optString("trackId", ""));
                addArtistScore(artistScore, t, 1);
            }
        }
        List<Map.Entry<String, Integer>> ranked = new ArrayList<>(artistScore.entrySet());
        ranked.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<String> basis = new ArrayList<>();
        for (int i = 0; i < ranked.size() && basis.size() < 2; i++) basis.add(ranked.get(i).getKey());
        JSONArray items = new JSONArray();
        Set<String> seen = new HashSet<>();
        if (fav != null) for (int i = 0; i < fav.length(); i++) seen.add(fav.optString(i, ""));
        for (String artist : basis) {
            try {
                JSONObject r = MusicOnline.searchAll(artist, false);
                JSONArray list = r.optJSONArray("items");
                if (list == null) continue;
                int added = 0;
                for (int i = 0; i < list.length() && added < 6 && items.length() < 12; i++) {
                    JSONObject t = list.optJSONObject(i);
                    if (t == null) continue;
                    String id = t.optString("id", "");
                    if (id.isEmpty() || !seen.add(id)) continue;
                    items.put(t);
                    added++;
                }
            } catch (Exception ignored) {
            }
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("basis", new JSONArray(basis));
        out.put("items", items);
        RECOMMEND_CACHE = out;
        RECOMMEND_AT = System.currentTimeMillis();
        return out;
    }

    private static void addArtistScore(Map<String, Integer> map, JSONObject t, int weight) {
        if (t == null) return;
        JSONArray ar = t.optJSONArray("artists");
        if (ar == null) return;
        for (int i = 0; i < ar.length(); i++) {
            String a = ar.optString(i, "").trim();
            if (!a.isEmpty()) map.merge(a, weight, Integer::sum);
        }
    }

    /** 网易云/QQ 音乐热评（第三方上游失败时返回明确空列表，不阻塞播放页）。 */
    private static JSONObject musicComments(String platform, String remoteId) throws Exception {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("platform", platform);
        JSONArray items = new JSONArray();
        out.put("items", items);
        if (remoteId == null || remoteId.isEmpty()) return out;
        try {
            if ("wy".equals(platform)) {
                String url = "https://music.163.com/api/v1/resource/comments/R_SO_4_" + URLEncoder.encode(remoteId, "UTF-8")
                        + "?limit=20&offset=0";
                String text = MusicOnline.httpGet(url, "https://music.163.com/", "", 7000);
                JSONObject j = new JSONObject(text);
                JSONArray list = j.optJSONArray("hotComments");
                if (list == null || list.length() == 0) list = j.optJSONArray("comments");
                if (list != null) {
                    for (int i = 0; i < list.length() && i < 20; i++) {
                        JSONObject c = list.optJSONObject(i);
                        if (c == null) continue;
                        JSONObject user = c.optJSONObject("user");
                        JSONObject o = new JSONObject();
                        o.put("author", user == null ? "" : user.optString("nickname", ""));
                        o.put("avatar", user == null ? "" : user.optString("avatarUrl", ""));
                        o.put("content", c.optString("content", ""));
                        o.put("liked", c.optLong("likedCount", 0));
                        o.put("time", c.optLong("time", 0));
                        items.put(o);
                    }
                }
            } else if ("tx".equals(platform)) {
                String url = "https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_hot?g_tk=5381&format=json"
                        + "&inCharset=utf8&outCharset=utf-8&cid=205360772&reqtype=2&biztype=1&topid="
                        + URLEncoder.encode(remoteId, "UTF-8")
                        + "&cmd=6&needmusiccrit=0&pagenum=0&pagesize=20&lasthotcommentid=&domain=qq.com&ct=24&cv=101010";
                String text = MusicOnline.httpGet(url, "https://y.qq.com/", "", 7000);
                JSONObject j = new JSONObject(text);
                JSONArray list = j.optJSONArray("hotlist");
                if (list == null || list.length() == 0) list = j.optJSONArray("commentlist");
                if (list != null) {
                    for (int i = 0; i < list.length() && i < 20; i++) {
                        JSONObject c = list.optJSONObject(i);
                        if (c == null) continue;
                        JSONObject o = new JSONObject();
                        o.put("author", c.optString("nick", c.optString("uin", "")));
                        o.put("avatar", "");
                        o.put("content", c.optString("rootcommentcontent", c.optString("content", "")));
                        o.put("liked", c.optLong("praisenum", 0));
                        o.put("time", c.optLong("time", 0));
                        items.put(o);
                    }
                }
            }
        } catch (Exception e) {
            out.put("msg", "热评加载失败：" + e.getMessage());
        }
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