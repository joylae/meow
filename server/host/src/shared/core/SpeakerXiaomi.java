package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * 小爱音箱（MiNA）音响插件。
 *
 * <p><b>为什么用 MiNA 而不是 MIoT 加密接口</b>：小爱音箱的「放 URL」能力在
 * {@code api2.mina.mi.com} 的 ubus 上，认证只需要 {@code userId + serviceToken}
 * Cookie 与普通 JSON，不需要复刻 MIoT 的 RC4 信封；米家扫码登录（passport
 * longPolling/loginUrl）拿到 passToken 后，再用官方 securityTokenService 换
 * micoapi 的 serviceToken
 * 即可。
 *
 * <p><b>凭据落在哪</b>：只写本机数据目录的 {@code speaker-xiaomi.json}（仅属主可读写），
 * 不写日志、不回传前端；前端拿到的永远只有 loggedIn 和脱敏 userId。
 *
 * <p><b>扫码二维码</b>：前端用共享的 {@code utils/qr.qrSvg(loginUrl)} 渲染，
 * 后端不生成图片。扫码由手机米家 App 完成，本机只轮询 lp。
 *
 * <p><b>边界</b>：云端接口并非公开稳定协议，字段/接口可能变化；失败都会在
 * 诊断里给出 stage + 原始 message，不影响本地播放和其他音响。
 */
public final class SpeakerXiaomi {

    private SpeakerXiaomi() {
    }

    private static final String ACCOUNT = "https://account.xiaomi.com";
    private static final String MINA = "https://api2.mina.mi.com";
    private static final String AUTH_FILE = "speaker-xiaomi.json";
    private static final String UA_MINA =
            "MiHome/6.0.103 (com.xiaomi.mihome; build:6.0.103.1; iOS 14.4.0) Alamofire/6.0.103 MICO/iOSApp/appStore/6.0.103";
    private static final String UA_LOGIN_IOS =
            "APP/com.xiaomi.mihome APPV/11.3.203 iosPassportSDK/4.2.50 iOS/26.3.1 MK/aVBob25lMTcsMg== DEVT/aVBob25l DEVS/aU9T BRA/QXBwbGU= L/zh_CN";

    /** 需要 player_play_music 而非 player_play_url 的硬件型号（来自 MiService / xiaomusic）。 */
    private static final Set<String> MUSIC_API_MODELS = new HashSet<String>(Arrays.asList(
            "LX04", "LX05", "L05B", "L05C", "L06", "L06A", "LX06",
            "X08A", "X10A", "X08C", "X08E", "X8F", "X4B",
            "OH2", "OH2P", "X6A"
    ));

    private static final Object LOCK = new Object();

    private static String loginStatus = "idle"; // idle | waiting | success | error | expired
    private static String loginUrl = "";
    private static String loginMsg = "";
    private static long loginStartedAt = 0L;
    private static int loginGen = 0;

    private static JSONArray deviceCache = null;
    private static long deviceCacheAt = 0L;

    // ------------------------------------------------------------ 登录状态

    public static JSONObject status() throws Exception {
        JSONObject auth = loadAuth();
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("loggedIn", auth != null);
        out.put("configured", auth != null);
        if (auth != null) {
            String userId = auth.optString("userId", "");
            out.put("account", new JSONObject()
                    .put("userIdTail", userId.length() > 4 ? userId.substring(userId.length() - 4) : "")
                    .put("savedAt", auth.optLong("savedAt", 0L)));
        }
        out.put("login", loginState());
        return out;
    }

    private static JSONObject loginState() throws Exception {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            o.put("status", loginStatus);
            o.put("msg", loginMsg);
            if ("waiting".equals(loginStatus) || "error".equals(loginStatus)) {
                if (!loginUrl.isEmpty()) o.put("loginUrl", loginUrl);
            }
            o.put("startedAt", loginStartedAt);
            return o;
        }
    }

    // ------------------------------------------------------------ 扫码登录

    /**
     * 开始一次米家扫码登录：同步拿到二维码内容与长轮询地址，后台等待扫码。
     * 返回 login 状态（含 loginUrl）。
     */
    public static JSONObject startQr() {
        final int gen;
        synchronized (LOCK) {
            gen = ++loginGen;
            loginStatus = "waiting";
            loginUrl = "";
            loginMsg = "正在获取米家登录二维码…";
            loginStartedAt = System.currentTimeMillis();
        }
        final String deviceId = randomAlnum(16);
        final String passO = randomHex(16);
        final String ua = buildLoginUa(deviceId, passO);
        try {
            Map<String, String> cookies = new LinkedHashMap<String, String>();
            cookies.put("deviceId", deviceId);
            cookies.put("pass_o", passO);
            cookies.put("uLocale", "zh_CN");

            Resp sl = request("GET", ACCOUNT + "/pass/serviceLogin?_json=true&sid=mijia&_locale=zh_CN",
                    null, cookies, ua, 15000);
            JSONObject slj = parseJson(sl.body);
            String location = slj.optString("location", "");
            if (location.isEmpty()) {
                return loginFail(gen, "serviceLogin 未返回 location：" + shortText(sl.body));
            }
            if (location.startsWith("/")) location = ACCOUNT + location;
            // 与原实现一致：先访问一次 location 建立会话 cookie（已有登录时可能返回 ok）。
            try {
                request("GET", location, null, cookies, ua, 15000);
            } catch (Exception ignored) {
            }
            Map<String, String> query = parseQuery(location);
            query.put("theme", "");
            query.put("bizDeviceType", "");
            query.put("_hasLogo", "false");
            query.put("_qrsize", "240");
            query.put("_dc", String.valueOf(System.currentTimeMillis()));
            String loginStart = ACCOUNT + "/longPolling/loginUrl?" + formEncode(query);
            Resp qr = request("GET", loginStart, null, cookies, ua, 15000);
            JSONObject qrj = parseJson(qr.body);
            String qrContent = qrj.optString("loginUrl", "");
            final String lp = qrj.optString("lp", "");
            if (qrContent.isEmpty() || lp.isEmpty()) {
                return loginFail(gen, "loginUrl 未返回二维码：" + shortText(qr.body));
            }
            synchronized (LOCK) {
                if (gen != loginGen) return loginState();
                loginUrl = qrContent;
                loginMsg = "请使用米家 App 扫描二维码并确认登录";
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    waitForScan(gen, deviceId, ua, lp);
                }
            }, "meow-xiaomi-login");
            t.setDaemon(true);
            t.start();
            return loginState();
        } catch (Exception e) {
            return loginFail(gen, "获取米家二维码失败：" + e.getMessage());
        }
    }

    private static JSONObject loginFail(int gen, String msg) {
        synchronized (LOCK) {
            if (gen == loginGen) {
                loginStatus = "error";
                loginMsg = msg;
            }
            return loginStateSafe();
        }
    }

    private static JSONObject loginStateSafe() {
        JSONObject o = new JSONObject();
        try {
            o.put("status", loginStatus);
            o.put("msg", loginMsg);
            if (("waiting".equals(loginStatus) || "error".equals(loginStatus)) && !loginUrl.isEmpty()) {
                o.put("loginUrl", loginUrl);
            }
            o.put("startedAt", loginStartedAt);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static void waitForScan(int gen, String deviceId, String ua, String lp) {
        try {
            // lp 长轮询最长约 120 秒，未扫码会超时；这是协议本身的行为。
            Resp r = request("GET", lp, null, new LinkedHashMap<String, String>(), ua, 135000);
            JSONObject j = parseJson(r.body);
            if (j.optInt("code", 0) != 0) {
                failGen(gen, "米家登录失败：" + j.optString("desc", j.optString("message", shortText(r.body))));
                return;
            }
            String passToken = j.optString("passToken", "");
            String userId = j.optString("userId", "");
            String cUserId = j.optString("cUserId", "");
            String location = j.optString("location", "");
            if (passToken.isEmpty() || userId.isEmpty() || location.isEmpty()) {
                failGen(gen, "米家登录响应缺少凭据：" + shortText(r.body));
                return;
            }
            if (location.startsWith("/")) location = ACCOUNT + location;

            Map<String, String> cbCookies = new LinkedHashMap<String, String>();
            request("GET", location, null, cbCookies, ua, 15000);
            if (!cUserId.isEmpty()) cbCookies.put("cUserId", cUserId);

            // 用 passToken 换 micoapi 的 serviceToken（MiAccount.login('micoapi') 的等价流程）。
            Map<String, String> ac = new LinkedHashMap<String, String>();
            ac.put("sdkVersion", "3.9");
            ac.put("deviceId", deviceId);
            ac.put("userId", userId);
            ac.put("passToken", passToken);
            Resp sr = request("GET", ACCOUNT + "/pass/serviceLogin?sid=micoapi&_json=true", null, ac, UA_LOGIN_IOS, 15000);
            JSONObject sj = parseJson(sr.body);
            if (sj.optInt("code", -1) != 0) {
                failGen(gen, "换取小爱服务凭据失败（sid=micoapi）："
                        + sj.optString("desc", sj.optString("message", shortText(sr.body))));
                return;
            }
            String loc = sj.optString("location", "");
            String nonce = sj.optString("nonce", "");
            String ssecurity = sj.optString("ssecurity", "");
            if (loc.isEmpty() || nonce.isEmpty() || ssecurity.isEmpty()) {
                failGen(gen, "micoapi serviceLogin 缺少 location/nonce/ssecurity");
                return;
            }
            if (loc.startsWith("/")) loc = ACCOUNT + loc;
            String nsec = "nonce=" + nonce + "&" + ssecurity;
            String sign = b64(sha1(nsec.getBytes(StandardCharsets.UTF_8)));
            String tokenUrl = loc + (loc.contains("?") ? "&" : "?")
                    + "clientSign=" + URLEncoder.encode(sign, "UTF-8");
            Map<String, String> tokenCookies = new LinkedHashMap<String, String>();
            tokenCookies.put("deviceId", deviceId);
            tokenCookies.put("userId", userId);
            tokenCookies.put("passToken", passToken);
            request("GET", tokenUrl, null, tokenCookies, UA_LOGIN_IOS, 15000);
            String serviceToken = tokenCookies.get("serviceToken");
            if (serviceToken == null || serviceToken.isEmpty()) {
                failGen(gen, "未拿到 micoapi serviceToken（可能账号被限制或回调被拦截）");
                return;
            }
            JSONObject auth = new JSONObject();
            auth.put("deviceId", deviceId);
            auth.put("ua", ua);
            auth.put("userId", userId);
            auth.put("cUserId", cUserId);
            auth.put("passToken", passToken);
            auth.put("serviceToken", serviceToken);
            auth.put("savedAt", System.currentTimeMillis());
            // 与 loginGen 同锁检查后再落盘：避免用户在等待扫码期间退出登录/重新获取二维码后，
            // 旧的后台轮询线程又把过期凭据写回文件。
            synchronized (LOCK) {
                if (gen != loginGen) return;
                DataPaths.write(AUTH_FILE, auth.toString(2));
                DataPaths.restrictFile(DataPaths.file(AUTH_FILE));
                loginStatus = "success";
                loginMsg = "米家账号已连接";
                loginUrl = "";
                deviceCache = null;
                deviceCacheAt = 0L;
            }
            MusicLog.info("speaker", "xiaomi login success userIdTail=" + (userId.length() > 4 ? userId.substring(userId.length() - 4) : ""));
        } catch (Exception e) {
            failGen(gen, "等待米家扫码失败：" + e.getMessage());
        }
    }

    private static void failGen(int gen, String msg) {
        synchronized (LOCK) {
            if (gen != loginGen) return;
            loginStatus = "expired";
            loginMsg = msg;
        }
        MusicLog.warn("speaker", "xiaomi login failed: " + msg);
    }

    public static JSONObject logout() throws Exception {
        synchronized (LOCK) {
            loginGen++;
            loginStatus = "idle";
            loginUrl = "";
            loginMsg = "";
            deviceCache = null;
            deviceCacheAt = 0L;
        }
        try {
            DataPaths.file(AUTH_FILE).delete();
        } catch (Exception ignored) {
        }
        return status();
    }

    // ------------------------------------------------------------ 设备列表

    public static JSONArray devices(boolean force) throws Exception {
        JSONObject auth = requireAuth();
        JSONArray cached;
        synchronized (LOCK) {
            if (!force && deviceCache != null && System.currentTimeMillis() - deviceCacheAt < 20000L) {
                return new JSONArray(deviceCache.toString());
            }
        }
        Resp r = null;
        JSONObject j = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            r = request("GET", MINA + "/admin/v2/device_list?master=0&requestId=" + requestId(),
                    null, minaCookies(auth), UA_MINA, 15000);
            j = parseJson(r.body);
            if (!isAuthFailure(r, j)) break;
            if (attempt == 0) {
                JSONObject refreshed = tryRefreshAuth();
                if (refreshed != null) {
                    auth = refreshed;
                    continue;
                }
            }
            invalidateAuth();
            throw new Exception("米家登录已过期，请重新扫码登录");
        }
        if (r.status != 200) {
            throw new Exception("小爱设备列表请求失败 HTTP " + r.status);
        }
        if (j.optInt("code", -1) != 0) {
            throw new Exception("小爱设备列表失败 code=" + j.optInt("code", -1)
                    + " " + j.optString("message", shortText(r.body)));
        }
        JSONArray data = j.optJSONArray("data");
        JSONArray out = new JSONArray();
        if (data != null) {
            for (int i = 0; i < data.length(); i++) {
                JSONObject d = data.optJSONObject(i);
                if (d == null) continue;
                JSONObject o = new JSONObject();
                String id = d.optString("deviceID", "");
                if (id.isEmpty()) continue;
                o.put("provider", "xiaomi");
                o.put("id", id);
                o.put("deviceId", id);
                o.put("name", d.optString("alias", d.optString("name", "小爱音箱")));
                o.put("alias", d.optString("alias", ""));
                o.put("hardware", d.optString("hardware", ""));
                o.put("model", d.optString("hardware", ""));
                o.put("miotDID", d.optString("miotDID", ""));
                o.put("online", d.optBoolean("online", true));
                out.put(o);
            }
        }
        synchronized (LOCK) {
            deviceCache = new JSONArray(out.toString());
            deviceCacheAt = System.currentTimeMillis();
        }        return out;
    }

    // ------------------------------------------------------------ 播放与控制

    private static final String DEFAULT_AUDIO_ID = "1732418460076477549";

    /** 推送音频 URL 到小爱音箱；按硬件型号自动选择 player_play_url / player_play_music。 */
    public static JSONObject play(String deviceId, String hardware, String url) throws Exception {
        return play(deviceId, hardware, url, "");
    }

    /** 带歌名版本：player_play_music 会尝试用歌名匹配小米曲库 audioID，带屏音箱可显示对应封面/歌词，失败回退默认值。 */
    public static JSONObject play(String deviceId, String hardware, String url, String title) throws Exception {
        if (deviceId == null || deviceId.isEmpty()) throw new Exception("缺少小爱设备 deviceId");
        if (url == null || url.isEmpty()) throw new Exception("缺少可推送的音频地址");
        String model = hardware == null ? "" : hardware;
        JSONObject out = new JSONObject();
        if (MUSIC_API_MODELS.contains(model)) {
            // 对齐 songloft 非触屏路径：固定用默认占位 audioID，只把我们的流地址作为播放源；
            // 不要用云端搜索结果里的 audioID（可能是会员曲，设备会先试播云端片段再失败）。
            JSONObject m = playMusic(deviceId, url, DEFAULT_AUDIO_ID);
            if (m.optBoolean("ok", false)) return m;
            // 型号表可能过期：失败后再试一次 player_play_url
            JSONObject u = playUrl(deviceId, url);
            if (u.optBoolean("ok", false)) return u;
            out.put("ok", false);
            out.put("msg", "player_play_music 失败：" + m.optString("msg", "") + "；player_play_url 失败：" + u.optString("msg", ""));
            return out;
        }
        JSONObject u = playUrl(deviceId, url);
        if (u.optBoolean("ok", false)) return u;
        JSONObject m = playMusic(deviceId, url, findAudioId(title));
        if (m.optBoolean("ok", false)) return m;
        out.put("ok", false);
        out.put("msg", "player_play_url 失败：" + u.optString("msg", "") + "；player_play_music 失败：" + m.optString("msg", ""));
        return out;
    }

    /** 用歌名查小米曲库 audioID；属于带屏音箱封面/歌词增强，任何失败都回退默认值，不阻塞播放。 */
    private static String findAudioId(String title) {
        if (title == null || title.trim().isEmpty()) return DEFAULT_AUDIO_ID;
        try {
            JSONObject auth = requireAuth();
            String q = URLEncoder.encode(title.trim(), "UTF-8");
            Resp r = request("GET", MINA + "/music/search?query=" + q + "&queryType=1&offset=0&count=6&timestamp="
                    + System.currentTimeMillis(), null, minaCookies(auth), UA_MINA, 6000);
            JSONObject j = parseJson(r.body);
            JSONObject data = j.optJSONObject("data");
            JSONArray list = data == null ? null : data.optJSONArray("songList");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject song = list.optJSONObject(i);
                    String id = song == null ? "" : song.optString("audioID", "");
                    if (!id.isEmpty()) return id;
                }
            }
        } catch (Exception ignored) {
        }
        return DEFAULT_AUDIO_ID;
    }

    private static JSONObject playUrl(String deviceId, String url) throws Exception {
        JSONObject msg = new JSONObject();
        msg.put("url", url);
        // 对齐 songloft miot：普通推送 type=2，keepLight 模式才用 type=1。
        msg.put("type", 2);
        msg.put("media", "app_ios");
        JSONObject r = ubus(deviceId, "player_play_url", "mediaplayer", msg);
        int code = r.optInt("code", -1);
        if (code == 0) return new JSONObject().put("ok", true);
        return new JSONObject().put("ok", false).put("msg", "code=" + code + " " + r.optString("message", ""));
    }

    private static JSONObject playMusic(String deviceId, String url, String audioId) throws Exception {
        if (audioId == null || audioId.isEmpty()) audioId = DEFAULT_AUDIO_ID;
        String cpId = "355454500";
        JSONObject itemId = new JSONObject();
        itemId.put("audio_id", audioId);
        itemId.put("cp", new JSONObject()
                .put("album_id", "-1")
                .put("episode_index", 0)
                .put("id", cpId)
                .put("name", "xiaowei"));
        JSONObject item = new JSONObject();
        item.put("item_id", itemId);
        item.put("stream", new JSONObject().put("url", url));
        JSONArray items = new JSONArray().put(item);
        JSONObject payload = new JSONObject();
        // 与 MiService.play_by_music_url(_type=2) 对齐：默认 type=2 时 audio_type 为空；
        // _type=1 才填 "MUSIC"（用于 TTS 播报后继续播放/部分型号灯环）。
        payload.put("audio_type", "");
        payload.put("audio_items", items);
        payload.put("list_params", new JSONObject()
                .put("listId", "-1")
                .put("loadmore_offset", 0)
                .put("origin", "xiaowei")
                .put("type", "MUSIC"));
        JSONObject music = new JSONObject();
        music.put("payload", payload);
        music.put("play_behavior", "REPLACE_ALL");
        JSONObject msg = new JSONObject();
        msg.put("startaudioid", audioId);
        // 安卓内置 org.json 会把 "/" 转义成 "\/"；嵌套的 music 字符串经外层再转义后
        // 变成 "http:\\/\\/..."，小爱固件的简易 JSON 解析可能把反斜杠当 URL 字符导致拉流失败。
        // 对齐 JS JSON.stringify：music 内部保持 http:// 原样（外层的转义由 msg.toString 负责）。
        msg.put("music", music.toString().replace("\\/", "/"));
        JSONObject r = ubus(deviceId, "player_play_music", "mediaplayer", msg);
        int code = r.optInt("code", -1);
        if (code == 0) return new JSONObject().put("ok", true);
        return new JSONObject().put("ok", false).put("msg", "code=" + code + " " + r.optString("message", ""));
    }

    public static JSONObject pause(String deviceId) throws Exception {
        return ubusOk(deviceId, "player_play_operation", "mediaplayer",
                new JSONObject().put("action", "pause").put("media", "app_ios"));
    }

    public static JSONObject resume(String deviceId) throws Exception {
        return ubusOk(deviceId, "player_play_operation", "mediaplayer",
                new JSONObject().put("action", "play").put("media", "app_ios"));
    }

    public static JSONObject stop(String deviceId) throws Exception {
        return ubusOk(deviceId, "player_play_operation", "mediaplayer",
                new JSONObject().put("action", "stop").put("media", "app_ios"));
    }

    public static JSONObject setVolume(String deviceId, int volume) throws Exception {
        JSONObject msg = new JSONObject()
                .put("volume", Math.max(0, Math.min(100, volume)))
                .put("media", "app_ios");
        return ubusOk(deviceId, "player_set_volume", "mediaplayer", msg);
    }

    public static JSONObject status(String deviceId) throws Exception {
        JSONObject r = ubus(deviceId, "player_get_play_status", "mediaplayer",
                new JSONObject().put("media", "app_ios"));
        JSONObject out = new JSONObject();
        int code = r.optInt("code", -1);
        out.put("ok", code == 0);
        if (code != 0) {
            out.put("msg", "code=" + code + " " + r.optString("message", ""));
            return out;
        }
        JSONObject data = r.optJSONObject("data");
        JSONObject info = null;
        if (data != null) {
            String s = data.optString("info", "");
            if (s.startsWith("{")) {
                try {
                    info = new JSONObject(s);
                } catch (Exception ignored) {
                }
            }
        }
        int st = info == null ? -1 : info.optInt("status", -1);
        if (info != null && info.has("volume")) out.put("volume", Math.max(0, Math.min(100, info.optInt("volume", 0))));
        // 小爱 status=1 表示正在播放（xiaomusic 实际判定）；0 时可能暂停/停止，统一按 paused 处理并让前端结合本地状态。
        if (st == 1) out.put("state", "playing");
        else if (st == 0) out.put("state", "paused");
        else out.put("state", "unknown");
        return out;
    }

    private static JSONObject ubusOk(String deviceId, String method, String path, JSONObject message) throws Exception {
        JSONObject r = ubus(deviceId, method, path, message);
        int code = r.optInt("code", -1);
        if (code == 0) return new JSONObject().put("ok", true);
        return new JSONObject().put("ok", false).put("msg", "code=" + code + " " + r.optString("message", ""));
    }

    static JSONObject ubus(String deviceId, String method, String path, JSONObject message) throws Exception {
        JSONObject auth = requireAuth();
        // 安卓 org.json 会把 URL 里的 "/" 转义成 "\/"；小爱 UBus/固件的解析器把反斜杠当普通字符，
        // 导致 url 变成 http:\/\/... 无法拉流（云端仍回 code=0）。这里输出标准 JSON（斜杠不转义），
        // 与 JS JSON.stringify 保持一致（实测 LX06 播放 URL 依赖这一点）。
        String msgText = message == null ? "{}" : message.toString().replace("\\/", "/");
        for (int attempt = 0; attempt < 2; attempt++) {
            Map<String, String> form = new LinkedHashMap<String, String>();
            form.put("deviceId", deviceId);
            form.put("message", msgText);
            form.put("method", method);
            form.put("path", path);
            form.put("requestId", requestId());
            Resp r = request("POST", MINA + "/remote/ubus", form, minaCookies(auth), UA_MINA, 15000);
            JSONObject j = parseJson(r.body);
            if (isAuthFailure(r, j)) {
                if (attempt == 0) {
                    JSONObject refreshed = tryRefreshAuth();
                    if (refreshed != null) {
                        auth = refreshed;
                        continue;
                    }
                }
                invalidateAuth();
                throw new Exception("米家登录已过期，请重新扫码登录");
            }
            if (j == null) throw new Exception("小爱服务返回空响应");
            return j;
        }
        throw new Exception("米家登录已过期，请重新扫码登录");
    }

    /**
     * 用保存的 passToken/userId/deviceId 换新的 micoapi serviceToken（对齐 xiaomusic qrcode_login 的刷新思路）。
     * 失败返回 null，不删除原凭据；调用方在 401/auth 失败时调用，成功则写回文件。
     */
    static JSONObject tryRefreshAuth() {
        JSONObject auth = loadAuth();
        if (auth == null) return null;
        String passToken = auth.optString("passToken", "");
        String userId = auth.optString("userId", "");
        String deviceId = auth.optString("deviceId", "");
        if (passToken.isEmpty() || userId.isEmpty() || deviceId.isEmpty()) return null;
        try {
            Map<String, String> ac = new LinkedHashMap<String, String>();
            ac.put("sdkVersion", "3.9");
            ac.put("deviceId", deviceId);
            ac.put("userId", userId);
            ac.put("passToken", passToken);
            Resp sr = request("GET", ACCOUNT + "/pass/serviceLogin?sid=micoapi&_json=true", null, ac, UA_LOGIN_IOS, 15000);
            JSONObject sj = parseJson(sr.body);
            if (sj.optInt("code", -1) != 0) return null;
            String loc = sj.optString("location", "");
            String nonce = sj.optString("nonce", "");
            String ssecurity = sj.optString("ssecurity", "");
            if (loc.isEmpty() || nonce.isEmpty() || ssecurity.isEmpty()) return null;
            if (loc.startsWith("/")) loc = ACCOUNT + loc;
            String sign = b64(sha1(("nonce=" + nonce + "&" + ssecurity).getBytes(StandardCharsets.UTF_8)));
            String tokenUrl = loc + (loc.contains("?") ? "&" : "?") + "clientSign=" + URLEncoder.encode(sign, "UTF-8");
            Map<String, String> tokenCookies = new LinkedHashMap<String, String>();
            tokenCookies.put("deviceId", deviceId);
            tokenCookies.put("userId", userId);
            tokenCookies.put("passToken", passToken);
            request("GET", tokenUrl, null, tokenCookies, UA_LOGIN_IOS, 15000);
            String serviceToken = tokenCookies.get("serviceToken");
            if (serviceToken == null || serviceToken.isEmpty()) return null;
            auth.put("serviceToken", serviceToken);
            auth.put("savedAt", System.currentTimeMillis());
            synchronized (LOCK) {
                DataPaths.write(AUTH_FILE, auth.toString(2));
                DataPaths.restrictFile(DataPaths.file(AUTH_FILE));
                deviceCache = null;
                deviceCacheAt = 0L;
            }
            MusicLog.info("speaker", "xiaomi token refreshed without qr");
            return auth;
        } catch (Exception e) {
            MusicLog.warn("speaker", "xiaomi token refresh failed: " + e.getMessage());
            return null;
        }
    }

    /** TTS：优先 mibrain/text_to_speech（多数固件），失败回退旧 mediaplayer/player_play_tts。 */
    public static JSONObject tts(String deviceId, String text) throws Exception {
        if (deviceId == null || deviceId.isEmpty()) return new JSONObject().put("ok", false).put("msg", "缺少小爱设备 ID");
        if (text == null || text.trim().isEmpty()) return new JSONObject().put("ok", false).put("msg", "缺少播报内容");
        JSONObject msg = new JSONObject().put("text", text.trim());
        JSONObject r1 = ubus(deviceId, "text_to_speech", "mibrain", msg);
        if (r1.optInt("code", -1) == 0) {
            return new JSONObject().put("ok", true).put("endpoint", "mibrain");
        }
        String first = r1.optString("message", "code=" + r1.optInt("code", -1));
        JSONObject r2 = ubus(deviceId, "player_play_tts", "mediaplayer", msg);
        if (r2.optInt("code", -1) == 0) {
            return new JSONObject().put("ok", true).put("endpoint", "mediaplayer");
        }
        return new JSONObject().put("ok", false).put("msg", "TTS 失败：" + first + " / " + r2.optString("message", "code=" + r2.optInt("code", -1)));
    }

    /**
     * 播报并等到基本播完（用于语音回复后恢复音乐）。
     * 先观察 playing（部分固件不报 TTS 状态时按文本长度保底等待），再连续两次非播放态收尾；最多 10 秒。
     */
    public static JSONObject speakWait(String deviceId, String text) throws Exception {
        JSONObject r = tts(deviceId, text);
        if (!r.optBoolean("ok", false)) return r;
        long start = System.currentTimeMillis();
        long minWait = Math.max(900L, Math.min(3500L, (text == null ? 0 : text.length()) * 150L));
        boolean observed = false;
        int idle = 0;
        while (System.currentTimeMillis() - start < 10000) {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            JSONObject st;
            try {
                st = status(deviceId);
            } catch (Exception e) {
                break;
            }
            String state = st.optString("state", "unknown");
            if ("playing".equals(state)) {
                observed = true;
                idle = 0;
                continue;
            }
            if (observed || System.currentTimeMillis() - start >= minWait) {
                idle++;
                if (idle >= 2) break;
            }
        }
        r.put("waitedMs", System.currentTimeMillis() - start);
        return r;
    }

    /**
     * 抢回小爱控制权：两轮 pause → stop，间隔 600ms（对齐 Songloft 的中断策略）。
     * 小爱固件在回答/媒体切换阶段可能忽略第一轮，第二轮的落定等待是必要的；回执失败不抛错，由调用方决定是否继续。
     */
    public static JSONObject interrupt(String deviceId) throws Exception {
        int accepted = 0;
        String lastErr = "";
        for (int round = 0; round < 2; round++) {
            try {
                JSONObject p = ubusOk(deviceId, "player_play_operation", "mediaplayer",
                        new JSONObject().put("action", "pause").put("media", "app_ios"));
                if (p.optBoolean("ok", false)) accepted++;
                else lastErr = p.optString("msg", "");
                JSONObject s = ubusOk(deviceId, "player_play_operation", "mediaplayer",
                        new JSONObject().put("action", "stop").put("media", "app_ios"));
                if (s.optBoolean("ok", false)) accepted++;
                else lastErr = s.optString("msg", "");
            } catch (Exception e) {
                lastErr = e.getMessage() == null ? "interrupt failed" : e.getMessage();
                break;
            }
            if (round == 0) {
                try {
                    Thread.sleep(600);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return new JSONObject().put("ok", true).put("accepted", accepted).put("msg", lastErr);
    }

    /** 对齐 MiService.mi_request：HTTP 401 或业务 message 含 auth 时视为凭据失效。 */
    private static boolean isAuthFailure(Resp r, JSONObject j) {
        if (r != null && (r.status == 401 || r.status == 403)) return true;
        if (j == null) return false;
        if (j.optInt("code", -1) == 401) return true;
        String msg = j.optString("message", "") + " " + j.optString("msg", "") + " " + j.optString("desc", "");
        return msg.toLowerCase().contains("auth");
    }

    static void invalidateAuth() {
        try {
            DataPaths.file(AUTH_FILE).delete();
        } catch (Exception ignored) {
        }
        synchronized (LOCK) {
            deviceCache = null;
            deviceCacheAt = 0L;
        }
        MusicLog.warn("speaker", "xiaomi auth expired, cleared local credential");
    }

    // ------------------------------------------------------------ 内存/文件凭据

    static JSONObject loadAuth() {
        try {
            String raw = DataPaths.read(AUTH_FILE);
            if (raw == null || raw.trim().isEmpty()) return null;
            JSONObject a = new JSONObject(raw);
            if (a.optString("userId", "").isEmpty()
                    || a.optString("serviceToken", "").isEmpty()
                    || a.optString("deviceId", "").isEmpty()) return null;
            return a;
        } catch (Exception e) {
            return null;
        }
    }

    static JSONObject requireAuth() throws Exception {
        JSONObject a = loadAuth();
        if (a == null) throw new Exception("尚未连接米家账号，请先在 音乐 → 来源与设置 → 音响与输出 扫码登录");
        return a;
    }

    static Map<String, String> minaCookies(JSONObject auth) {
        Map<String, String> c = new LinkedHashMap<String, String>();
        c.put("userId", auth.optString("userId", ""));
        c.put("serviceToken", auth.optString("serviceToken", ""));
        return c;
    }

    // ------------------------------------------------------------ HTTP（复用 Outbound 代理）

    static final class Resp {
        int status;
        String body = "";
        String url = "";
    }

    /**
     * 发请求并跟随重定向，把每一跳 Set-Cookie 收进 cookies。
     * 用 {@link Outbound#open(URL)} 以复用设置页代理，不在插件里另写网络出口。
     */
    static Resp request(String method, String url, Map<String, String> form,
                                Map<String, String> cookies, String ua, int timeoutMs) throws Exception {
        String current = url;
        String m = method;
        Map<String, String> body = form;
        Resp last = new Resp();
        for (int hop = 0; hop < 8; hop++) {
            URL u = new URL(current);
            HttpURLConnection c = (HttpURLConnection) Outbound.open(u);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(timeoutMs > 0 ? timeoutMs : 15000);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Connection", "close");
            if (!cookies.isEmpty()) c.setRequestProperty("Cookie", cookieHeader(cookies));
            if ("POST".equals(m) && body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                byte[] bytes = formEncode(body).getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(bytes.length);
                OutputStream os = c.getOutputStream();
                os.write(bytes);
                os.close();
            }
            int code = c.getResponseCode();
            collectCookies(c, cookies);
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = readBody(in, c);
            last.status = code;
            last.body = text;
            last.url = current;
            String loc = c.getHeaderField("Location");
            c.disconnect();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                if (loc == null || loc.trim().isEmpty()) return last;
                current = new URL(u, loc).toString();
                if (code == 303 || ((code == 301 || code == 302) && "POST".equals(m))) {
                    m = "GET";
                    body = null;
                }
                continue;
            }
            return last;
        }
        return last;
    }

    private static String readBody(InputStream in, HttpURLConnection c) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1 && total < 4 * 1024 * 1024) {
            raw.write(buf, 0, n);
            total += n;
        }
        in.close();
        String enc = c.getHeaderField("Content-Encoding");
        byte[] bytes = raw.toByteArray();
        if (enc != null && enc.toLowerCase().contains("gzip")) {
            GZIPInputStream gz = new GZIPInputStream(new java.io.ByteArrayInputStream(bytes));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while ((n = gz.read(buf)) != -1) out.write(buf, 0, n);
            gz.close();
            bytes = out.toByteArray();
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void collectCookies(HttpURLConnection c, Map<String, String> cookies) {
        Map<String, java.util.List<String>> hs = c.getHeaderFields();
        if (hs == null) return;
        for (Map.Entry<String, java.util.List<String>> e : hs.entrySet()) {
            if (e.getKey() == null || !"Set-Cookie".equalsIgnoreCase(e.getKey()) || e.getValue() == null) continue;
            for (String line : e.getValue()) {
                if (line == null) continue;
                // 大多数 Java 实现每条 Set-Cookie 一行；若被合并，按 ", name=" 粗略拆开
                for (String part : line.split(",(?=\\s*[A-Za-z0-9_\\-]+=)")) {
                    String first = part.split(";", 2)[0].trim();
                    int eq = first.indexOf('=');
                    if (eq <= 0) continue;
                    String k = first.substring(0, eq).trim();
                    String v = first.substring(eq + 1).trim();
                    if (!k.isEmpty()) cookies.put(k, v);
                }
            }
        }
    }

    private static String cookieHeader(Map<String, String> cookies) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ 工具

    static JSONObject parseJson(String text) {
        if (text == null) return new JSONObject();
        String s = text.trim();
        if (s.startsWith("&&&START&&&")) s = s.substring("&&&START&&&".length());
        try {
            return new JSONObject(s);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static Map<String, String> parseQuery(String url) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        try {
            String q = new URI(url).getRawQuery();
            if (q == null) return out;
            for (String kv : q.split("&")) {
                if (kv.isEmpty()) continue;
                int eq = kv.indexOf('=');
                String k = eq < 0 ? kv : kv.substring(0, eq);
                String v = eq < 0 ? "" : kv.substring(eq + 1);
                out.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String formEncode(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        try {
            for (Map.Entry<String, String> e : map.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"));
                sb.append('=');
                sb.append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
            }
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    private static String requestId() {
        return "app_ios_" + randomAlnum(30);
    }

    private static String randomAlnum(int n) {
        String chars = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
        Random r = new Random();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }

    private static String randomHex(int n) {
        String chars = "0123456789abcdef";
        Random r = new Random();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }

    /** 按 qrcode_login.py 的 UA 结构生成；随机段每次登录更换，避免固定指纹。 */
    private static String buildLoginUa(String deviceId, String passO) {
        String hex = "0123456789ABCDEF";
        Random r = new Random();
        StringBuilder a = new StringBuilder();
        for (int i = 0; i < 40; i++) a.append(hex.charAt(r.nextInt(16)));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 32; i++) b.append(hex.charAt(r.nextInt(16)));
        StringBuilder c = new StringBuilder();
        for (int i = 0; i < 32; i++) c.append(hex.charAt(r.nextInt(16)));
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < 40; i++) d.append(hex.charAt(r.nextInt(16)));
        return "Android-15-11.0.701-Xiaomi-23046RP50C-OS2.0.212.0.VMYCNXM-"
                + a + "-CN-" + c + "-" + b + "-SmartHome-MI_APP_STORE-"
                + a + "|" + d + "|" + passO + "-64";
    }

    private static String sha1(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        return new String(md.digest(data), StandardCharsets.ISO_8859_1);
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    private static String shortText(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 180 ? t.substring(0, 180) + "…" : t;
    }
}
