package routes;

import core.KtvDiscoveryLan;
import core.KtvLibrary;
import core.KtvRoomService;
import core.MusicLibrary;
import core.MusicLog;
import core.MusicMuse;
import core.MusicOnline;
import org.json.JSONArray;
import org.json.JSONObject;
import platform.HttpExchange;

import java.io.IOException;
import java.util.Map;

/**
 * KTV 房间接口。显式注册在 ApiServer 路由表中。
 *
 * <p>路径：
 * POST   /api/ktv/rooms                         创建房间（TV）
 * GET    /api/ktv/rooms                         房间列表
 * GET    /api/ktv/rooms/{id}?token=            轮询快照
 * DELETE /api/ktv/rooms/{id}?token=            关闭房间（TV）
 * POST   /api/ktv/rooms/{id}/pair              手机配对（pair 或 code）
 * POST   /api/ktv/rooms/{id}/command           房间命令（token 头/query/body）
 * GET    /api/ktv/rooms/{id}/status            诊断摘要
 */
public final class KtvRoutes {

    private KtvRoutes() {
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
            if ("/ktv/remote".equals(path) && "GET".equalsIgnoreCase(method)) {
                Api.cors(ex);
                ex.getResponseHeaders().set("Cache-Control", "no-store");
                Api.sendText(ex, 200, KtvRemotePage.html(), "text/html; charset=utf-8");
                return;
            }
            if ("/api/ktv/desc".equals(path)) {
                if (!"GET".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use GET"));
                    return;
                }
                JSONObject out = new JSONObject();
                out.put("ok", false);
                JSONArray rooms = KtvRoomService.listRooms();
                for (int i = 0; i < rooms.length(); i++) {
                    JSONObject r = rooms.optJSONObject(i);
                    if (r == null) continue;
                    if (!"open".equals(r.optString("status", "open"))) continue;
                    String id = r.optString("id", "");
                    if (id.isEmpty()) continue;
                    out.put("ok", true);
                    out.put("roomId", id);
                    out.put("roomName", r.optString("name", "Meow KTV 房间"));
                    out.put("name", r.optString("name", "Meow KTV 房间"));
                    out.put("code", r.optString("code", ""));
                    out.put("udn", "uuid:meow-ktv-" + id);
                    break;
                }
                if (!out.optBoolean("ok", false)) out.put("msg", "no active KTV room");
                send(ex, out);
                return;
            }
            if ("/api/ktv/discover".equals(path)) {
                if (!"GET".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use GET"));
                    return;
                }
                Map<String, String> q = Api.query(ex);
                int timeout = 2500;
                try {
                    timeout = Integer.parseInt(q.getOrDefault("timeout", "2500"));
                } catch (Exception ignored) {
                }
                JSONArray rooms = KtvDiscoveryLan.discover(timeout);
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("rooms", rooms);
                out.put("count", rooms.length());
                send(ex, out);
                return;
            }
            if ("/api/ktv/library".equals(path)) {
                send(ex, KtvLibrary.snapshot());
                return;
            }
            if ("/api/ktv/favorites".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    send(ex, 405, MusicLibrary.err("method", "use POST"));
                    return;
                }
                send(ex, KtvLibrary.toggleFavorite(Api.readJson(ex)));
                return;
            }
            if ("/api/ktv/history".equals(path)) {
                if ("DELETE".equalsIgnoreCase(method)) {
                    KtvLibrary.clearHistory();
                    send(ex, new JSONObject().put("ok", true));
                    return;
                }
                send(ex, KtvLibrary.snapshot());
                return;
            }
            if ("/api/ktv/rooms".equals(path)) {
                if ("POST".equalsIgnoreCase(method)) {
                    send(ex, KtvRoomService.createRoom(Api.readJson(ex)));
                } else if ("GET".equalsIgnoreCase(method)) {
                    send(ex, MusicLibrary.ok("rooms", KtvRoomService.listRooms()));
                } else {
                    send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                }
                return;
            }
            if (path.startsWith("/api/ktv/rooms/")) {
                String rest = path.substring("/api/ktv/rooms/".length());
                String[] seg = rest.split("/");
                String roomId = seg.length > 0 ? seg[0] : "";
                String sub = seg.length > 1 ? seg[1] : "";
                if (roomId.isEmpty()) {
                    send(ex, 404, MusicLibrary.err("not_found", "missing room id"));
                    return;
                }
                if ("pair".equals(sub)) {
                    if (!"POST".equalsIgnoreCase(method)) {
                        send(ex, 405, MusicLibrary.err("method", "use POST"));
                        return;
                    }
                    JSONObject body = Api.readJson(ex);
                    send(ex, KtvRoomService.pair(roomId, body));
                    return;
                }
                if ("command".equals(sub)) {
                    if (!"POST".equalsIgnoreCase(method)) {
                        send(ex, 405, MusicLibrary.err("method", "use POST"));
                        return;
                    }
                    JSONObject body = Api.readJson(ex);
                    String token = tokenOf(ex, body);
                    send(ex, KtvRoomService.command(roomId, body, token));
                    return;
                }
                if ("status".equals(sub)) {
                    String token = tokenOf(ex, null);
                    JSONObject s = KtvRoomService.snapshotForPoll(roomId, token);
                    if (s.optBoolean("ok", false)) {
                        JSONObject room = s.optJSONObject("room");
                        JSONObject out = new JSONObject();
                        out.put("ok", true);
                        out.put("revision", room == null ? 0 : room.optLong("revision", 0));
                        out.put("status", room == null ? "" : room.optString("status", ""));
                        out.put("queueLength", room == null || room.optJSONArray("queue") == null
                                ? 0 : room.optJSONArray("queue").length());
                        out.put("current", room == null ? JSONObject.NULL : room.opt("current"));
                        out.put("serverNow", System.currentTimeMillis());
                        out.put("metrics", MusicLog.metrics());
                        out.put("recentLogs", MusicLog.recent("ktv", 12));
                        send(ex, out);
                    } else send(ex, s);
                    return;
                }
                if (sub.isEmpty()) {
                    if ("GET".equalsIgnoreCase(method)) {
                        String token = tokenOf(ex, null);
                        send(ex, KtvRoomService.snapshotForPoll(roomId, token));
                    } else if ("DELETE".equalsIgnoreCase(method)) {
                        String token = tokenOf(ex, null);
                        send(ex, KtvRoomService.closeRoom(roomId, token));
                    } else {
                        send(ex, 405, MusicLibrary.err("method", "method not allowed"));
                    }
                    return;
                }
            }
            if ("/api/ktv/songs".equals(path)) {
                Map<String, String> q = Api.query(ex);
                String kw = q.getOrDefault("q", "").trim();
                String scope = q.getOrDefault("scope", "all").trim();
                int page = 1;
                int pageSize = 60;
                try {
                    page = Integer.parseInt(q.getOrDefault("page", "1"));
                } catch (Exception ignored) {
                }
                try {
                    pageSize = Integer.parseInt(q.getOrDefault("pageSize", "60"));
                } catch (Exception ignored) {
                }
                // 本地、在线音乐、B 站视频/Muse 并行：本地先出结果，网络源最多等多路中最慢的一路，
                // 不再把 在线音乐(3 平台) + B 站 + Muse 串行相加（原来最坏十几秒）。
                long t0 = System.currentTimeMillis();
                final String kwF = kw;
                final JSONArray[] asyncOut = { new JSONArray(), new JSONArray() };
                Thread tOnline = null;
                Thread tVideos = null;
                if (!kw.isEmpty() && !"local".equals(scope)) {
                    tOnline = new Thread(() -> {
                        try {
                            asyncOut[0] = MusicOnline.searchForKtv(kwF, 20);
                        } catch (Exception e) {
                            MusicLog.warn("ktv", "search online failed: " + e.getMessage());
                        }
                    }, "ktv-search-online");
                    tOnline.setDaemon(true);
                    tOnline.start();
                    if (!"music".equals(scope)) {
                        tVideos = new Thread(() -> {
                            JSONArray v = new JSONArray();
                            try {
                                JSONArray bili = MusicOnline.searchBiliForKtv(kwF, 12);
                                for (int i = 0; bili != null && i < bili.length(); i++) v.put(bili.opt(i));
                                if (MusicMuse.enabled()) {
                                    JSONArray muse = MusicMuse.search(kwF, 12);
                                    for (int i = 0; muse != null && i < muse.length(); i++) v.put(muse.opt(i));
                                }
                            } catch (Exception e) {
                                MusicLog.warn("ktv", "search videos failed: " + e.getMessage());
                            }
                            asyncOut[1] = v;
                        }, "ktv-search-videos");
                        tVideos.setDaemon(true);
                        tVideos.start();
                    }
                }
                JSONObject local = MusicLibrary.listTracks(kw, "", "ktv", page, pageSize);
                long deadline = t0 + 7000L;
                joinUntil(tOnline, deadline);
                joinUntil(tVideos, deadline);
                JSONArray online = asyncOut[0];
                JSONArray videos = asyncOut[1];
                JSONArray localItems = local.optJSONArray("items");
                int localTotal = local.optInt("total", 0);
                local.put("localItems", localItems == null ? new JSONArray() : localItems);
                local.put("localTotal", localTotal);
                local.put("online", online);
                local.put("videos", videos);
                Object itemsObj = local.has("items") ? local.opt("items") : new JSONArray();
                local.put("items", itemsObj);
                local.put("total", localTotal + online.length() + videos.length());
                local.put("q", kw);
                local.put("scope", scope);
                JSONObject counts = new JSONObject();
                counts.put("local", localTotal);
                counts.put("online", online.length());
                counts.put("videos", videos.length());
                local.put("counts", counts);
                MusicLog.count("ktv.search", true);
                MusicLog.info("ktv", "songs search q=" + kw + " local=" + localTotal
                        + " online=" + online.length() + " videos=" + videos.length()
                        + " ms=" + (System.currentTimeMillis() - t0));
                send(ex, local);
                return;
            }
            if ("/api/ktv/videos".equals(path)) {
                Map<String, String> q = Api.query(ex);
                String kw = q.getOrDefault("q", "").trim();
                if (kw.isEmpty()) kw = "KTV 伴奏";
                String lang = q.getOrDefault("lang", "").trim();
                String source = q.getOrDefault("source", "").trim();
                long vt0 = System.currentTimeMillis();
                final String vkw = kw;
                final String vlang = lang;
                final boolean hasQuery = !q.getOrDefault("q", "").trim().isEmpty();
                JSONArray items = new JSONArray();
                if ("muse".equals(source)) {
                    if (MusicMuse.enabled()) {
                        items = hasQuery ? MusicMuse.search(vkw, 15, vlang) : MusicMuse.hot(15, vlang);
                    }
                } else if ("bili".equals(source)) {
                    items = MusicOnline.searchBiliForKtv(vkw, 20);
                } else {
                    final JSONArray[] vref = { new JSONArray(), new JSONArray() };
                    Thread tb = new Thread(() -> {
                        try {
                            vref[0] = MusicOnline.searchBiliForKtv(vkw, 20);
                        } catch (Exception e) {
                            MusicLog.warn("ktv", "videos bili failed: " + e.getMessage());
                        }
                    }, "ktv-videos-bili");
                    tb.setDaemon(true);
                    tb.start();
                    Thread tm = new Thread(() -> {
                        try {
                            if (MusicMuse.enabled()) {
                                vref[1] = hasQuery ? MusicMuse.search(vkw, 12, vlang) : MusicMuse.hot(15, vlang);
                            }
                        } catch (Exception e) {
                            MusicLog.warn("ktv", "videos muse failed: " + e.getMessage());
                        }
                    }, "ktv-videos-muse");
                    tm.setDaemon(true);
                    tm.start();
                    long deadline = vt0 + 7000L;
                    joinUntil(tb, deadline);
                    joinUntil(tm, deadline);
                    items = vref[0];
                    JSONArray muse = vref[1];
                    for (int mi = 0; mi < muse.length(); mi++) items.put(muse.opt(mi));
                }
                JSONObject out = MusicLibrary.ok("items", items);
                out.put("q", kw);
                MusicLog.count("ktv.videos", items.length() > 0);
                MusicLog.info("ktv", "videos q=" + kw + " n=" + items.length()
                        + " ms=" + (System.currentTimeMillis() - vt0));
                send(ex, out);
                return;
            }
            if ("/api/ktv/charts".equals(path)) {
                Map<String, String> q = Api.query(ex);
                String type = q.getOrDefault("type", "hot");
                JSONObject out = MusicOnline.charts(type);
                if (!out.optBoolean("ok", false)) MusicLog.warn("ktv", "charts " + type + " failed: " + out.optString("msg", ""));
                send(ex, out);
                return;
            }
            send(ex, 404, MusicLibrary.err("not_found", "unknown ktv endpoint"));
        } catch (Exception e) {
            System.out.println("[ktv] " + path + " error: " + e);
            MusicLog.error("ktv", path + " error: " + e.getMessage());
            send(ex, 500, MusicLibrary.err("internal", String.valueOf(e.getMessage())));
        }
    }

    /** 限时等待后台搜索结果线程，超时不再阻塞响应（线程为 daemon，会随请求超时自行结束）。 */
    private static void joinUntil(Thread t, long deadlineMs) {
        if (t == null) return;
        try {
            long left = deadlineMs - System.currentTimeMillis();
            if (left > 0) t.join(left);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static String tokenOf(HttpExchange ex, JSONObject body) {
        String t = ex.getRequestHeaders().getFirst("X-Ktv-Token");
        if (t == null || t.trim().isEmpty()) t = Api.q(ex, "token");
        if ((t == null || t.trim().isEmpty()) && body != null) t = body.optString("token", "");
        return t == null ? "" : t.trim();
    }

    private static void send(HttpExchange ex, JSONObject o) throws IOException {
        send(ex, 200, o);
    }

    private static void send(HttpExchange ex, int code, JSONObject o) throws IOException {
        Api.cors(ex);
        Api.sendJson(ex, code, o.toString());
    }
}