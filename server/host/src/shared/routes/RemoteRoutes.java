package routes;

import org.json.JSONArray;
import org.json.JSONObject;
import platform.HttpExchange;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class RemoteRoutes {
    private static final Map<String, Room> ROOMS = new HashMap<>();
    private static final long PAIR_MS = 120_000;
    private static final long IDLE_MS = 12 * 60 * 60_000L;
    private static final long ONLINE_MS = 8_000;
    private static final long COMMAND_MS = 4_000;

    private RemoteRoutes() {}

    private static final class Room {
        final String screen = UUID.randomUUID().toString();
        final String pair = UUID.randomUUID().toString();
        String phone;
        long seen;
        long phoneSeen;
        long seq;
        JSONObject state = new JSONObject();
        final ArrayDeque<JSONObject> commands = new ArrayDeque<>();

        Room(long now) {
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
            body = new JSONObject(Api.read(ex.getRequestBody(), 32 * 1024));
        } catch (IOException e) {
            Api.sendError(ex, 413, "遥控请求过大");
            return;
        } catch (org.json.JSONException e) {
            Api.sendError(ex, 400, "遥控请求格式错误");
            return;
        }
        JSONObject result = dispatch(path.substring("/api/remote/".length()), body, System.currentTimeMillis());
        Api.sendJson(ex, 200, result.toString());
    }

    static synchronized JSONObject dispatch(String op, JSONObject body, long now) throws Exception {
        ROOMS.values().removeIf(r -> now - r.seen > (r.phone == null ? PAIR_MS : IDLE_MS));
        JSONObject ok = new JSONObject().put("ok", true);
        if ("open".equals(op)) {
            if (ROOMS.size() >= 64) return error("busy");
            Room room = new Room(now);
            ROOMS.put(room.screen, room);
            return ok.put("token", room.screen).put("pair", room.pair);
        }
        String token = body.optString("token", "");
        if (token.isEmpty()) return error("expired");
        for (Room r : ROOMS.values()) {
            boolean screen = token.equals(r.screen);
            boolean phone = token.equals(r.phone);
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
                if (r.phone == null) return ok.put("paired", false);
                r.seen = now;
                JSONObject state = body.optJSONObject("state");
                if (state != null && state.toString().length() <= 16000) r.state = state;
                long ack = body.optLong("ack", 0);
                // 轮询响应可能丢失。收到大屏确认才移除，断线前的按键不能在重连时补发。
                while (!r.commands.isEmpty()) {
                    JSONObject cmd = r.commands.peek();
                    if (cmd.getLong("id") > ack && now - cmd.getLong("at") < COMMAND_MS) break;
                    r.commands.remove();
                }
                return ok.put("paired", true).put("online", now - r.phoneSeen < ONLINE_MS)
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
