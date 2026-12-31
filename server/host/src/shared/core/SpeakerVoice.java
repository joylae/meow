package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 小爱语音指令桥（参考 Songloft mIOT 插件的对话监听思路）。
 *
 * <p>小爱不会把语音主动推给第三方，只能定时轮询设备的对话记录：
 * 大多数型号走 {@code userprofile.mina.mi.com/device_profile/v2/conversation}，
 * M01 走 UBus {@code nlp_result_get}。拿到原始提问后：
 * <ol>
 *   <li>只识别明确的 Meow 音乐指令，其它闲聊继续交给小爱；</li>
 *   <li>用两轮 pause → stop 打断小爱自己的回答，避免和小爱云端音乐打架；</li>
 *   <li>把指令放进待执行队列，由前端 {@code musicVoice.ts} 统一执行（队列、搜索、播放状态都在前端）；</li>
 *   <li>前端执行失败或查询“在播放什么”时，通过 {@code SpeakerXiaomi.speakWait} 播报 TTS。</li>
 * </ol>
 *
 * <p>为避免应用没打开时把小爱打断后无人接管，只有前端心跳在 15 秒内才处理指令；
 * 非点歌类指令还要求 Meow 当前正在把声音输出到这台小爱。
 */
public final class SpeakerVoice {

    private SpeakerVoice() {
    }

    private static final String CONFIG_FILE = "speaker-voice.json";
    private static final String CONV_URL = "https://userprofile.mina.mi.com/device_profile/v2/conversation";
    private static final String UA_CONV = "Android-7.1.1-1.0.0-ONEPLUS A3010-136-%s APP/xiaomi.smarthome APPV/62830";
    private static final long FRONTEND_ACTIVE_MS = 15000L;

    private static final Object LOCK = new Object();
    private static boolean configLoaded = false;
    private static boolean enabled = true;
    private static Thread worker = null;
    private static volatile boolean running = false;

    private static volatile long lastPollAt = 0L;
    private static volatile String lastError = "";
    private static volatile int deviceCount = 0;
    private static JSONObject frontState = null;
    private static final List<JSONObject> EVENTS = new ArrayList<JSONObject>();
    private static long nextEventId = 1L;
    private static JSONObject lastCommand = null;
    private static final Map<String, Long> LAST_TS = new HashMap<String, Long>();
    private static final Set<String> PRIMED = new HashSet<String>();

    // ------------------------------------------------------------ 生命周期

    private static void loadConfig() {
        if (configLoaded) return;
        synchronized (LOCK) {
            if (configLoaded) return;
            try {
                String raw = DataPaths.read(CONFIG_FILE);
                if (raw != null && !raw.trim().isEmpty()) {
                    JSONObject j = new JSONObject(raw);
                    enabled = j.optBoolean("enabled", true);
                }
            } catch (Exception ignored) {
            }
            configLoaded = true;
        }
    }

    /** 幂等启动后台监听线程；未登录米家时线程只空闲等待，不发起外网请求。 */
    public static void start() {
        loadConfig();
        synchronized (LOCK) {
            if (worker != null && worker.isAlive()) return;
            running = true;
            worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "meow-xiaomi-voice");
            worker.setDaemon(true);
            worker.start();
        }
    }

    public static boolean isEnabled() {
        loadConfig();
        synchronized (LOCK) {
            return enabled;
        }
    }

    private static final class Cmd {
        String type;
        String query = "";
        boolean localOnly;
        boolean artistOnly;
    }

    public static JSONObject status() throws Exception {
        loadConfig();
        JSONObject out = new JSONObject();
        boolean loggedIn = SpeakerXiaomi.loadAuth() != null;
        synchronized (LOCK) {
            out.put("ok", true);
            out.put("enabled", enabled);
            out.put("running", running);
            out.put("loggedIn", loggedIn);
            out.put("frontendActive", frontendActiveLocked());
            out.put("pendingEvents", EVENTS.size());
            out.put("lastPollAt", lastPollAt);
            out.put("lastError", lastError);
            out.put("deviceCount", deviceCount);
            out.put("pollIntervalMs", 2000);
            if (lastCommand != null) out.put("lastCommand", new JSONObject(lastCommand.toString()));
            else out.put("lastCommand", JSONObject.NULL);
        }
        return out;
    }

    public static JSONObject setEnabled(boolean on) throws Exception {
        loadConfig();
        synchronized (LOCK) {
            enabled = on;
            if (!on) EVENTS.clear();
        }
        JSONObject cfg = new JSONObject().put("enabled", on).put("updatedAt", System.currentTimeMillis());
        DataPaths.write(CONFIG_FILE, cfg.toString(2));
        if (on) start();
        return status();
    }

    public static JSONObject updateFrontState(JSONObject in) throws Exception {
        JSONObject s = new JSONObject();
        s.put("outputProvider", in.optString("outputProvider", "local"));
        s.put("outputDeviceId", in.optString("outputDeviceId", ""));
        s.put("outputName", in.optString("outputName", ""));
        s.put("hasTrack", in.optBoolean("hasTrack", false));
        s.put("playing", in.optBoolean("playing", false));
        s.put("title", in.optString("title", ""));
        s.put("artist", in.optString("artist", ""));
        s.put("queueLen", in.optInt("queueLen", 0));
        s.put("positionMs", in.optLong("positionMs", 0L));
        s.put("at", System.currentTimeMillis());
        synchronized (LOCK) {
            frontState = s;
        }
        return new JSONObject().put("ok", true);
    }

    public static JSONObject events() throws Exception {
        loadConfig();
        JSONArray arr = new JSONArray();
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            // 前端断线/关闭期间积压的旧指令不补发，避免重新打开 App 时突然播放很久以前点的歌。
            for (int i = EVENTS.size() - 1; i >= 0; i--) {
                if (now - EVENTS.get(i).optLong("at", 0L) > 12000L) {
                    if (lastCommand != null && lastCommand.optLong("id", -1L) == EVENTS.get(i).optLong("id", -2L)) {
                        try {
                            lastCommand.put("ok", false);
                            lastCommand.put("result", "已过期未执行");
                        } catch (Exception ignored) {
                        }
                    }
                    EVENTS.remove(i);
                }
            }
            if (enabled) {
                for (JSONObject ev : EVENTS) arr.put(new JSONObject(ev.toString()));
            }
        }
        return new JSONObject().put("ok", true).put("events", arr).put("now", now);
    }

    public static JSONObject ack(long id, boolean ok, String result) throws Exception {
        synchronized (LOCK) {
            for (int i = EVENTS.size() - 1; i >= 0; i--) {
                if (EVENTS.get(i).optLong("id", -1L) == id) EVENTS.remove(i);
            }
            if (lastCommand != null && lastCommand.optLong("id", -1L) == id) {
                lastCommand.put("ok", ok);
                lastCommand.put("result", result == null ? "" : result);
                lastCommand.put("ackedAt", System.currentTimeMillis());
            }
        }
        return new JSONObject().put("ok", true);
    }

    /** 前端收到失败/查询回复时调用：播报并等待基本结束，便于随后恢复原曲。 */
    public static JSONObject speak(JSONObject device, String text) throws Exception {
        String deviceId = device == null ? "" : device.optString("deviceId", device.optString("id", ""));
        if (deviceId.isEmpty()) return new JSONObject().put("ok", false).put("msg", "缺少小爱设备 ID");
        try {
            JSONObject r = SpeakerXiaomi.speakWait(deviceId, text);
            if (r.optBoolean("ok", false)) {
                MusicLog.info("speaker", "voice tts ok device=" + device.optString("name", "") + " chars=" + (text == null ? 0 : text.length()));
            } else {
                lastError = "TTS 失败：" + r.optString("msg", "");
                MusicLog.warn("speaker", "voice tts failed: " + r.optString("msg", ""));
            }
            return r;
        } catch (Exception e) {
            lastError = "TTS 异常：" + e.getMessage();
            return new JSONObject().put("ok", false).put("msg", e.getMessage());
        }
    }

    // ------------------------------------------------------------ 后台轮询

    private static void loop() {
        while (running) {
            long sleep = 2000L;
            try {
                loadConfig();
                if (!enabled) {
                    sleep = 1000L;
                    continue;
                }
                JSONObject auth = SpeakerXiaomi.loadAuth();
                if (auth == null) {
                    sleep = 3000L;
                    continue;
                }
                JSONArray devs;
                try {
                    devs = SpeakerXiaomi.devices(false);
                } catch (Exception e) {
                    lastError = "获取小爱设备失败：" + e.getMessage();
                    sleep = 5000L;
                    continue;
                }
                deviceCount = devs.length();
                for (int i = 0; i < devs.length() && i < 6; i++) {
                    JSONObject d = devs.optJSONObject(i);
                    if (d == null) continue;
                    String id = d.optString("deviceId", d.optString("id", ""));
                    if (id.isEmpty()) continue;
                    pollDevice(d, id);
                }
                lastPollAt = System.currentTimeMillis();
            } catch (Throwable t) {
                lastError = t.getMessage() == null ? "语音监听异常" : t.getMessage();
                sleep = 5000L;
            }
            try {
                Thread.sleep(sleep);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private static void pollDevice(JSONObject dev, String deviceId) {
        String hardware = dev.optString("hardware", "");
        JSONArray msgs;
        try {
            msgs = fetchConversations(deviceId, hardware);
        } catch (Exception e) {
            lastError = "读取对话记录失败：" + e.getMessage();
            return;
        }
        if (msgs == null) return;

        List<JSONObject> sorted = new ArrayList<JSONObject>();
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject m = msgs.optJSONObject(i);
            if (m != null) sorted.add(m);
        }
        Collections.sort(sorted, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return Long.compare(a.optLong("time", 0L), b.optLong("time", 0L));
            }
        });

        long last;
        synchronized (LOCK) {
            if (!PRIMED.contains(deviceId)) {
                // 首轮只用服务端记录建立基线，绝不执行历史对话；没有历史记录则基线为 0，下一条新消息可执行。
                PRIMED.add(deviceId);
                long base = 0L;
                for (JSONObject m : sorted) base = Math.max(base, m.optLong("time", 0L));
                LAST_TS.put(deviceId, base);
                return;
            }
            last = LAST_TS.containsKey(deviceId) ? LAST_TS.get(deviceId) : 0L;
        }
        long maxSeen = last;
        int handled = 0;
        for (JSONObject m : sorted) {
            long t = m.optLong("time", 0L);
            if (t <= 0L || t <= last) continue;
            if (t > maxSeen) maxSeen = t;
            if (handled < 3) {
                handleConversation(dev, deviceId, t, m.optString("query", ""));
                handled++;
            }
            last = t;
        }
        synchronized (LOCK) {
            long cur = LAST_TS.containsKey(deviceId) ? LAST_TS.get(deviceId) : 0L;
            LAST_TS.put(deviceId, Math.max(cur, maxSeen));
        }
    }

    /** 返回 null 表示读取失败（不能当成“没有记录”去更新基线）；空数组表示确实没有记录。 */
    private static JSONArray fetchConversations(String deviceId, String hardware) throws Exception {
        JSONObject auth = SpeakerXiaomi.requireAuth();
        if ("M01".equalsIgnoreCase(hardware == null ? "" : hardware)) {
            JSONObject r = SpeakerXiaomi.ubus(deviceId, "nlp_result_get", "mibrain", new JSONObject());
            JSONObject data = r.optJSONObject("data");
            if (data == null) return null;
            if (data.has("code") && data.optInt("code", 0) != 0) return null;
            String info = data.optString("info", "");
            if (info.isEmpty()) return new JSONArray();
            JSONObject infoJ = SpeakerXiaomi.parseJson(info);
            JSONArray arr = infoJ.optJSONArray("result");
            JSONArray out = new JSONArray();
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String nlpStr = it.optString("nlp", "");
                if (nlpStr.isEmpty()) continue;
                JSONObject nlp = SpeakerXiaomi.parseJson(nlpStr);
                JSONObject meta = nlp.optJSONObject("meta");
                long ts = meta == null ? 0L : parseLong(meta.opt("timestamp"));
                if (ts <= 0L) continue;
                String q = "";
                JSONObject resp = nlp.optJSONObject("response");
                JSONArray ans = resp == null ? null : resp.optJSONArray("answer");
                if (ans != null && ans.length() > 0) {
                    JSONObject a = ans.optJSONObject(0);
                    if (a != null) {
                        JSONObject intent = a.optJSONObject("intention");
                        q = intent == null ? "" : intent.optString("query", "");
                        if (q.isEmpty()) q = a.optString("question", "");
                    }
                }
                if (!q.trim().isEmpty()) out.put(new JSONObject().put("time", ts).put("query", q));
            }
            return out;
        }

        Map<String, String> cookies = new LinkedHashMap<String, String>();
        cookies.put("userId", auth.optString("userId", ""));
        cookies.put("serviceToken", auth.optString("serviceToken", ""));
        cookies.put("yetAnotherServiceToken", auth.optString("serviceToken", ""));
        cookies.put("cUserId", auth.optString("cUserId", ""));
        cookies.put("deviceId", deviceId);
        String ua = String.format(UA_CONV, deviceId);
        String url = CONV_URL + "?source=dialogu&hardware=" + URLEncoder.encode(hardware == null ? "" : hardware, "UTF-8")
                + "&timestamp=" + System.currentTimeMillis() + "&limit=5";
        SpeakerXiaomi.Resp r = SpeakerXiaomi.request("GET", url, null, cookies, ua, 15000);
        if (r.status == 401 || r.status == 403) {
            if (SpeakerXiaomi.tryRefreshAuth() != null) {
                lastError = "小爱凭据已自动刷新";
                return null;
            }
            SpeakerXiaomi.invalidateAuth();
            lastError = "米家登录已过期，请重新扫码登录";
            return null;
        }
        if (r.status != 200) {
            lastError = "读取对话记录 HTTP " + r.status;
            return null;
        }
        JSONObject j = SpeakerXiaomi.parseJson(r.body);
        Object dataObj = j.opt("data");
        JSONObject dataJ = null;
        if (dataObj instanceof JSONObject) dataJ = (JSONObject) dataObj;
        else if (dataObj instanceof String) {
            String s = (String) dataObj;
            if (!s.trim().isEmpty()) dataJ = SpeakerXiaomi.parseJson(s);
        }
        if (dataJ == null) return null;
        JSONArray records = dataJ.optJSONArray("records");
        JSONArray out = new JSONArray();
        if (records == null) return out;
        for (int i = 0; i < records.length(); i++) {
            JSONObject rec = records.optJSONObject(i);
            if (rec == null) continue;
            long ts = parseLong(rec.opt("time"));
            if (ts <= 0L) continue;
            String q = rec.optString("query", "");
            if (q.trim().isEmpty()) {
                JSONArray ans = rec.optJSONArray("answers");
                if (ans != null) {
                    for (int k = 0; k < ans.length(); k++) {
                        JSONObject a = ans.optJSONObject(k);
                        if (a == null) continue;
                        String txt = a.optString("text", "");
                        if (!txt.isEmpty()) {
                            q = txt;
                            break;
                        }
                    }
                }
            }
            if (!q.trim().isEmpty()) out.put(new JSONObject().put("time", ts).put("query", q));
        }
        return out;
    }

    private static long parseLong(Object v) {
        if (v == null) return 0L;
        if (v instanceof Number) return ((Number) v).longValue();
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    // ------------------------------------------------------------ 指令识别与事件

    private static boolean frontendActiveLocked() {
        return frontState != null && System.currentTimeMillis() - frontState.optLong("at", 0L) < FRONTEND_ACTIVE_MS;
    }

    private static void handleConversation(JSONObject dev, String deviceId, long time, String query) {
        JSONObject fs;
        synchronized (LOCK) {
            if (!frontendActiveLocked()) return;
            try {
                fs = new JSONObject(frontState.toString());
            } catch (Exception e) {
                return;
            }
        }
        JSONObject cmd;
        try {
            cmd = parseCommand(query);
        } catch (Exception e) {
            return;
        }
        if (cmd == null) return;
        String type = cmd.optString("type", "");
        if (!"play".equals(type)) {
            // 非点歌指令只在这台小爱正是 Meow 当前输出、且有播放会话时接管；否则交还小爱原生处理。
            boolean sameSpeaker = "xiaomi".equals(fs.optString("outputProvider", ""))
                    && deviceId.equals(fs.optString("outputDeviceId", ""))
                    && fs.optBoolean("hasTrack", false);
            if (!sameSpeaker) return;
        }
        // 抢回控制权：打断小爱自己的回答（失败也继续，至少尝试执行 Meow 指令）。
        // 暂停/继续交给小爱原生处理最稳（不会清掉已加载的流），这里不打断，只排队让前端同步状态。
        // 点歌必须立即打断：否则小爱会先播报“为你播放试听版”（周杰伦等 VIP 曲库）并启动云端试听流，
        // 几秒后我们才用 DLNA 切到完整版，用户会误以为猫窝在放试听版。
        if (!"pause".equals(type) && !"resume".equals(type)) {
            try {
                SpeakerXiaomi.interrupt(deviceId);
            } catch (Exception e) {
                lastError = "打断小爱失败：" + e.getMessage();
            }
        }
        try {
            JSONObject ev = new JSONObject();
            long id;
            synchronized (LOCK) {
                id = nextEventId++;
                ev.put("id", id);
                ev.put("type", type);
                ev.put("query", cmd.optString("query", ""));
                ev.put("localOnly", cmd.optBoolean("localOnly", false));
                ev.put("artistOnly", cmd.optBoolean("artistOnly", false));
                ev.put("device", new JSONObject(dev.toString()));
                ev.put("front", fs);
                ev.put("rawQuery", query == null ? "" : query);
                ev.put("conversationTime", time);
                ev.put("at", System.currentTimeMillis());
                EVENTS.add(ev);
                if (EVENTS.size() > 10) EVENTS.remove(0);
                lastCommand = new JSONObject(ev.toString()).put("result", "pending");
            }
            MusicLog.info("speaker", "voice cmd type=" + type + " query=" + cmd.optString("query", "")
                    + " device=" + dev.optString("name", "") + " id=" + id);
            MusicLog.count("speaker.voice", true);
        } catch (Exception e) {
            lastError = "创建语音指令失败：" + e.getMessage();
        }
    }

    /**
     * 解析用户原始提问；返回 {type, query, localOnly, artistOnly}，不是 Meow 音乐指令返回 null。
     * 只识别明确点歌/切歌/停止/查询在播，其它对话继续交给小爱原生处理。
     */
    public static JSONObject parseCommand(String raw) throws Exception {
        String s = raw == null ? "" : raw.trim();
        s = s.replaceAll("^[\\s,，。.!！?？~～、]+", "").replaceAll("[\\s,，。.!！?？~～、]+$", "");
        s = s.replaceFirst("^(小爱同学|小爱)[，,、\\s]*", "").trim();
        if (s.isEmpty()) return null;

        // 查询正在播放
        if (isStatusQuery(s)) {
            return new JSONObject().put("type", "status").put("query", "").put("localOnly", false).put("artistOnly", false);
        }
        // 下一首 / 上一首 / 停止
        if (s.matches("^(下一首|下一曲|下一首歌|下一首歌曲|切歌|换一首|换首歌|换一首歌|跳过|跳过这首|下一首吧|下一首呀)$")) {
            return new JSONObject().put("type", "next").put("query", "").put("localOnly", false).put("artistOnly", false);
        }
        if (s.matches("^(上一首|上一曲|上一首歌|上一首歌曲|前一首|前一首歌|回到上一首|上一首吧|上一首呀)$")) {
            return new JSONObject().put("type", "prev").put("query", "").put("localOnly", false).put("artistOnly", false);
        }
        if (s.matches("^(停止|停止播放|停止音乐|别放了|别唱了|关掉音乐|关闭音乐|停掉音乐|停止播放音乐|关音乐|停止这首歌)$")) {
            return new JSONObject().put("type", "stop").put("query", "").put("localOnly", false).put("artistOnly", false);
        }
        if (s.matches("^(暂停|暂停播放|暂停音乐|暂停一下|先暂停|先暂停一下)$")) {
            return new JSONObject().put("type", "pause").put("query", "").put("localOnly", false).put("artistOnly", false);
        }
        if (s.matches("^(继续|继续播放|继续放|继续听|接着放|接着播放|恢复播放|继续播)$")) {
            return new JSONObject().put("type", "resume").put("query", "").put("localOnly", false).put("artistOnly", false);
        }

        // 去掉礼貌前缀
        String p = s.replaceFirst("^(?:请|麻烦你?|帮我|给我|我要|我想|想要)[，,\\s]*", "").trim();
        boolean localOnly = false;
        String body = "";
        Matcher lm = Pattern.compile("^(?:播放|点播|放|来)(?:一首|首)?(?:本地歌曲|本地音乐|本地曲库|本地)(.*)$").matcher(p);
        if (lm.matches()) {
            localOnly = true;
            body = lm.group(1);
        } else {
            Matcher gm = Pattern.compile("^(?:播放|点播|放一首|来一首|听一首|听一下|放首|来首|听)\\s*(.+)$").matcher(p);
            if (gm.matches()) body = gm.group(1);
        }
        if (body == null) body = "";
        body = body.trim();
        if (body.isEmpty()) return null;
        boolean artistOnly = false;
        body = body.replaceAll("^[\\s,，。.!！?？~～、《》“”\"'‘’]+|[\\s,，。.!！?？~～、《》“”\"'‘’]+$", "").trim();
        body = body.replaceFirst("^(?:一首歌|一首|首歌|首|歌曲)\\s*", "");
        body = body.replaceFirst("(?:吧|呀|啊|好吗|可以吗|行吗)$", "").trim();
        // 语音识别偶尔会把结尾的“歌”重复成“歌歌/歌歌歌”（实测“播放周杰伦的歌”被识别成
        // “播放周杰伦的歌歌”），不归一化会落不到歌手意图，反而把整句当歌名搜出奇怪的 Live。
        body = body.replaceAll("歌{2,}$", "歌");
        if (body.endsWith("的歌") || body.endsWith("唱的歌")) {
            artistOnly = true;
            body = body.endsWith("唱的歌") ? body.substring(0, body.length() - 3) : body.substring(0, body.length() - 2);
        } else if (body.endsWith("的歌曲")) {
            artistOnly = true;
            body = body.substring(0, body.length() - 3);
        } else if (body.endsWith("歌曲") && body.length() > 2) {
            artistOnly = true;
            body = body.substring(0, body.length() - 2);
        }
        body = body.trim();
        if (body.isEmpty()) return null;
        if (body.length() > 60) body = body.substring(0, 60).trim();
        return new JSONObject().put("type", "play").put("query", body).put("localOnly", localOnly).put("artistOnly", artistOnly);
    }

    private static boolean isStatusQuery(String s) {
        if (s.length() > 24) return false;
        if (s.matches("^(?:现在|当前)?(?:播放|放|听)(?:的)?(?:是)?(?:什么|啥)(?:歌|歌曲|音乐)?(?:呀|啊|呢)?$")) return true;
        return s.contains("在播放什么") || s.contains("在放什么") || s.contains("放的什么歌")
                || s.contains("在听什么") || s.contains("听的什么歌") || s.contains("这是什么歌")
                || s.contains("什么歌名") || s.contains("谁唱的") || s.contains("播放的什么歌")
                || s.contains("现在放的什么") || s.contains("猫窝在播放");
    }
}
