package routes;

import org.json.JSONArray;
import org.json.JSONObject;
import platform.HttpExchange;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class RemoteRoutes {
    private static final Map<String, Room> ROOMS = new LinkedHashMap<>();
    private static final String DIRECT_ORIGIN = System.getenv("MEOW_REMOTE_ORIGIN");
    private static final long PAIR_MS = 120_000;
    private static final long IDLE_MS = 12 * 60 * 60_000L;
    private static final long ONLINE_MS = 8_000;
    private static final long COMMAND_MS = 4_000;

    private RemoteRoutes() {}

    private static final class Room {
        final String screen = UUID.randomUUID().toString();
        final String pair;
        final String id;
        String phone;
        long seen;
        long phoneSeen = -ONLINE_MS;
        long seq;
        JSONObject state = new JSONObject();
        final ArrayDeque<JSONObject> commands = new ArrayDeque<>();

        Room(long now, boolean direct) {
            pair = direct ? null : UUID.randomUUID().toString();
            id = direct ? UUID.randomUUID().toString() : null;
            seen = now;
        }
    }

    public static void handle(HttpExchange ex, String path) throws Exception {
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        if (!"POST".equals(ex.getRequestMethod())) {
            Api.sendError(ex, 405, "请使用 POST");
            return;
        }
        JSONObject body;
        try {
            // 大屏同步整季选集和中文分集标题，普通遥控指令仍使用小请求上限。
            int limit = "/api/remote/poll".equals(path) ? 512 * 1024 : 32 * 1024;
            body = new JSONObject(Api.read(ex.getRequestBody(), limit));
        } catch (IOException e) {
            Api.sendError(ex, 413, "遥控请求过大");
            return;
        } catch (org.json.JSONException e) {
            Api.sendError(ex, 400, "遥控请求格式错误");
            return;
        }
        // 仅受信内网部署显式开启。Origin 用于隔离浏览器页面，网络访问边界仍由部署端保证。
        boolean direct = DIRECT_ORIGIN != null && !DIRECT_ORIGIN.isEmpty()
                && DIRECT_ORIGIN.equals(ex.getRequestHeaders().getFirst("Origin"));
        JSONObject result = dispatch(path.substring("/api/remote/".length()), body, System.currentTimeMillis(), direct);
        Api.sendJson(ex, 200, result.toString());
    }

    static synchronized JSONObject dispatch(String op, JSONObject body, long now, boolean direct) throws Exception {
        ROOMS.values().removeIf(r -> now - r.seen > (r.id != null ? 2 * ONLINE_MS : r.phone == null ? PAIR_MS : IDLE_MS));
        JSONObject ok = new JSONObject().put("ok", true);
        boolean register = "register".equals(op);
        if ((register || "screens".equals(op)) && !direct) return error("disabled");
        if ("open".equals(op) || register) {
            if (ROOMS.size() >= 64) return error("busy");
            Room room = new Room(now, register);
            ROOMS.put(room.screen, room);
            return ok.put("token", room.screen).put("pair", room.pair).put("id", room.id);
        }
        String token = body.optString("token", "");
        if ("screens".equals(op)) {
            JSONArray screens = new JSONArray();
            Room selected = null;
            for (Room r : ROOMS.values()) {
                if (r.id == null || now - r.seen >= ONLINE_MS) continue;
                screens.put(new JSONObject().put("id", r.id).put("title", r.state.optString("title", "")));
                if (token.isEmpty() || token.equals(r.id)) selected = r;
            }
            if (selected != null && (!token.isEmpty() || screens.length() == 1)) {
                selected.phoneSeen = now;
                ok.put("target", selected.id).put("state", selected.state);
            }
            return ok.put("screens", screens);
        }
        if (token.isEmpty()) return error("expired");
        for (Room r : ROOMS.values()) {
            boolean screen = token.equals(r.screen);
            boolean phone = token.equals(r.phone) || (direct && "send".equals(op) && token.equals(r.id));
            if ("pair".equals(op) && r.phone == null && token.equals(r.pair)) {
                r.phone = UUID.randomUUID().toString();
                r.phoneSeen = r.seen = now;
                return ok.put("token", r.phone);
            }
            if (!screen && !phone) continue;
            if ("close".equals(op)) {
                ROOMS.remove(r.screen);
                return ok;
            }
            if (screen && "poll".equals(op)) {
                if (r.phone == null && r.id == null) return ok.put("paired", false);
                r.seen = now;
                JSONObject state = body.optJSONObject("state");
                if (state != null) r.state = state;
                long ack = body.optLong("ack", 0);
                // 轮询响应可能丢失。收到大屏确认才移除，断线前的按键不能在重连时补发。
                while (!r.commands.isEmpty()) {
                    JSONObject cmd = r.commands.peek();
                    if (cmd.getLong("id") > ack && now - cmd.getLong("at") < COMMAND_MS) break;
                    r.commands.remove();
                }
                return ok.put("paired", r.phone != null).put("online", now - r.phoneSeen < ONLINE_MS)
                        .put("commands", new JSONArray(r.commands));
            }
            if (phone && ("send".equals(op) || "status".equals(op))) {
                r.phoneSeen = now;
                boolean online = now - r.seen < ONLINE_MS;
                if ("send".equals(op)) {
                    if (!online) return error("offline");
                    String key = body.optString("key", "");
                    String value = body.optString("value", "").trim();
                    if (!valid(key, value)) return error("invalid");
                    if (r.commands.size() >= 32) return error("busy");
                    r.commands.add(new JSONObject().put("id", ++r.seq).put("at", now)
                            .put("key", key).put("value", value));
                    return ok;
                }
                return ok.put("online", online).put("state", r.state);
            }
            return error("invalid");
        }
        return error("expired");
    }

    private static boolean valid(String key, String value) {
        switch (key) {
            case "up": case "down": case "left": case "right": case "enter": case "back": case "home":
            case "play_pause": case "seek_back": case "seek_forward": case "prev": case "next":
            case "volume_up": case "volume_down":
                return value.isEmpty();
            case "ai":
                return value.length() <= 100;
            case "search": case "song":
                return !value.isEmpty() && value.length() <= 100;
            case "pick": case "remove":
                return value.matches("[0-9]+-[0-9]+");
            default:
                return false;
        }
    }

    private static JSONObject error(String code) throws Exception {
        return new JSONObject().put("ok", false).put("code", code);
    }
}
