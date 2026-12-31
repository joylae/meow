package routes;

import org.json.JSONObject;

public final class RemoteSelfTest {
    private static JSONObject call(String op, String token, long at) throws Exception {
        return RemoteRoutes.dispatch(op, new JSONObject().put("token", token), at, false);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        JSONObject room = call("open", "", 0);
        String screen = room.getString("token");
        String pair = room.getString("pair");
        check(!call("poll", screen, 100).getBoolean("paired"));
        String phone = call("pair", pair, 101).getString("token");
        check(!call("pair", pair, 102).getBoolean("ok"));
        check(!call("poll", phone, 103).getBoolean("ok"));
        check(!call("status", screen, 103).getBoolean("ok"));
        check(!call("close", pair, 104).getBoolean("ok"));
        JSONObject cmd = new JSONObject().put("token", phone).put("key", "unknown");
        check(!RemoteRoutes.dispatch("send", cmd, 105, false).getBoolean("ok"));
        for (String key : new String[]{"down", "enter"}) {
            check(RemoteRoutes.dispatch("send", cmd.put("key", key), 106, false).getBoolean("ok"));
        }
        JSONObject poll = new JSONObject().put("token", screen).put("state", new JSONObject().put("playing", true));
        check(RemoteRoutes.dispatch("poll", poll, 110, false).getJSONArray("commands").length() == 2);
        check(call("status", phone, 111).getJSONObject("state").getBoolean("playing"));
        check(RemoteRoutes.dispatch("poll", poll.put("ack", 1), 112, false).getJSONArray("commands")
                .getJSONObject(0).getString("key").equals("enter"));
        check(call("poll", screen, 4200).getJSONArray("commands").length() == 0);
        check(!RemoteRoutes.dispatch("send", cmd, 15000, false).getBoolean("ok"));
        check(call("poll", screen, 15001).getBoolean("paired"));
        check(call("close", screen, 15002).getBoolean("ok"));
        check(!call("status", phone, 15003).getBoolean("ok"));
        JSONObject ai = call("open", "", 15004);
        String controller = call("pair", ai.getString("pair"), 15005).getString("token");
        JSONObject ask = new JSONObject().put("token", controller).put("key", "ai");
        check(RemoteRoutes.dispatch("send", ask, 15006, false).getBoolean("ok"));
        check(RemoteRoutes.dispatch("send", ask.put("value", "有哪些台？"), 15007, false).getBoolean("ok"));
        check(!RemoteRoutes.dispatch("send", ask.put("value", new String(new char[101]).replace('\0', 'a')), 15008, false).getBoolean("ok"));
        check(RemoteRoutes.dispatch("send", ask.put("key", "song").put("value", "音乐"), 15009, false).getBoolean("ok"));
        check(call("poll", ai.getString("token"), 15010).getJSONArray("commands").length() == 3);
        check(call("close", controller, 15011).getBoolean("ok"));
        JSONObject other = call("open", "", 16000);
        check(!call("pair", other.getString("pair"), 140000).getBoolean("ok"));
        directScreens();
        System.out.println("RemoteSelfTest OK");
    }

    private static void directScreens() throws Exception {
        check(!call("register", "", 200000).getBoolean("ok"));
        check(!call("screens", "", 200000).getBoolean("ok"));
        JSONObject qr = call("open", "", 200000);
        JSONObject first = RemoteRoutes.dispatch("register", new JSONObject(), 200001, true);
        String id = first.getString("id");
        String receiver = first.getString("token");
        check(!first.has("pair") && !id.equals(receiver));
        JSONObject list = RemoteRoutes.dispatch("screens", new JSONObject(), 200002, true);
        check(list.getString("target").equals(id) && list.getJSONArray("screens").length() == 1);
        check(!list.toString().contains(receiver) && !list.toString().contains(qr.getString("pair")));
        check(!call("poll", id, 200003).getBoolean("ok"));
        check(!RemoteRoutes.dispatch("close", new JSONObject().put("token", id), 200003, true).getBoolean("ok"));
        JSONObject cmd = new JSONObject().put("token", id).put("key", "enter");
        check(!RemoteRoutes.dispatch("send", cmd, 200004, false).getBoolean("ok"));
        check(RemoteRoutes.dispatch("send", cmd, 200004, true).getBoolean("ok"));
        JSONObject second = RemoteRoutes.dispatch("register", new JSONObject(), 200005, true);
        check(!RemoteRoutes.dispatch("screens", new JSONObject(), 200006, true).has("target"));
        check(call("poll", second.getString("token"), 200007).getJSONArray("commands").length() == 0);
        JSONObject poll = new JSONObject().put("token", receiver).put("state", new JSONObject().put("title", "电影"));
        check(RemoteRoutes.dispatch("poll", poll, 200008, false).getJSONArray("commands").length() == 1);
        check(RemoteRoutes.dispatch("screens", cmd, 200009, true).getJSONObject("state").getString("title").equals("电影"));
        check(RemoteRoutes.dispatch("screens", new JSONObject(), 210000, true).getJSONArray("screens").length() == 0);
        check(!RemoteRoutes.dispatch("send", cmd, 210001, true).getBoolean("ok"));
        check(call("close", receiver, 210002).getBoolean("ok"));
        check(!call("poll", second.getString("token"), 220000).getBoolean("ok"));
    }
}
