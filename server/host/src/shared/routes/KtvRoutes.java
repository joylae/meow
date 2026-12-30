package routes;

import core.KtvRoomService;
import core.MusicLibrary;
import core.MusicLog;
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
                JSONObject local = MusicLibrary.listTracks(kw, "", "ktv", page, pageSize);
                JSONArray online = new JSONArray();
                JSONArray videos = new JSONArray();
                if (!kw.isEmpty() && !"local".equals(scope)) {
                    online = MusicOnline.searchForKtv(kw, 20);
                    if (!"music".equals(scope)) {
                        videos = MusicOnline.searchBiliForKtv(kw, 12);
                    }
                }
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
                        + " online=" + online.length() + " videos=" + videos.length());
                send(ex, local);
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