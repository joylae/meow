package routes;

import org.json.JSONObject;

public final class RemoteSelfTest {
    private static JSONObject call(String op, String token, long at) throws Exception {
        return RemoteRoutes.dispatch(op, new JSONObject().put("token", token), at);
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
        check(!RemoteRoutes.dispatch("send", cmd, 105).getBoolean("ok"));
        for (String key : new String[]{"down", "enter"}) {
            check(RemoteRoutes.dispatch("send", cmd.put("key", key), 106).getBoolean("ok"));
        }
        JSONObject poll = new JSONObject().put("token", screen).put("state", new JSONObject().put("playing", true));
        check(RemoteRoutes.dispatch("poll", poll, 110).getJSONArray("commands").length() == 2);
        check(call("status", phone, 111).getJSONObject("state").getBoolean("playing"));
        check(RemoteRoutes.dispatch("poll", poll.put("ack", 1), 112).getJSONArray("commands")
                .getJSONObject(0).getString("key").equals("enter"));
        check(call("poll", screen, 4200).getJSONArray("commands").length() == 0);
        check(!RemoteRoutes.dispatch("send", cmd, 15000).getBoolean("ok"));
        check(call("poll", screen, 15001).getBoolean("paired"));
        check(call("close", screen, 15002).getBoolean("ok"));
        check(!call("status", phone, 15003).getBoolean("ok"));
        JSONObject ai = call("open", "", 15004);
        String controller = call("pair", ai.getString("pair"), 15005).getString("token");
        JSONObject ask = new JSONObject().put("token", controller).put("key", "ai");
        check(RemoteRoutes.dispatch("send", ask, 15006).getBoolean("ok"));
        check(RemoteRoutes.dispatch("send", ask.put("value", "有哪些台？"), 15007).getBoolean("ok"));
        check(!RemoteRoutes.dispatch("send", ask.put("value", new String(new char[101]).replace('\0', 'a')), 15008).getBoolean("ok"));
        check(RemoteRoutes.dispatch("send", ask.put("key", "song").put("value", "音乐"), 15009).getBoolean("ok"));
        check(call("poll", ai.getString("token"), 15010).getJSONArray("commands").length() == 3);
        check(call("close", controller, 15011).getBoolean("ok"));
        JSONObject other = call("open", "", 16000);
        check(!call("pair", other.getString("pair"), 140000).getBoolean("ok"));
        System.out.println("RemoteSelfTest OK");
    }
}
