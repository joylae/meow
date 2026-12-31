package routes;

import core.Cast;
import core.CastLan;
import core.MusicLibrary;
import core.MusicLog;
import core.MusicLx;
import core.SpeakerAudio;
import core.SpeakerPlugins;
import core.SpeakerVoice;
import core.SpeakerXiaomi;
import org.json.JSONArray;
import org.json.JSONObject;
import platform.HttpExchange;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 音响插件路由（DLNA / UPnP 音响 + 小爱音箱）。
 *
 * <p>设计：
 * <ul>
 *   <li>设备发现/云端控制只走本机回环 API，不暴露到 LAN 旁路；</li>
 *   <li>音箱真正拉流使用 {@link CastLan} 的随机端口 + ct 令牌，只允许只读的
 *       {@code /api/music/stream} 与 {@code /api/proxy/stream}；</li>
 *   <li>在线曲目由服务端重新解析并包成局域网代理地址，前端不回传任意可代理 URL，
 *       避免 LAN 侧变成开放代理。</li>
 * </ul>
 */
public final class SpeakerRoutes {

    private SpeakerRoutes() {
    }

    /**
     * 小爱型号 → 同一台音箱的 DLNA 渲染端。小爱云播放接口在 LX06 等固件上可能
     * 「返回成功但云端播放器不拉局域网流」，而同一台音箱的 DLNA 渲染端可直接拉流，
     * 因此发现时按 UDN 关联，推流/控制/状态优先走 DLNA，语音/TTS 仍走小爱云接口。
     */
    private static final Map<String, JSONObject> XIAOMI_DLNA = new ConcurrentHashMap<String, JSONObject>();

    private static String normUdn(String s) {
        if (s == null) return "";
        String v = s.trim().toLowerCase();
        if (v.startsWith("uuid:")) v = v.substring(5);
        return v;
    }

    private static JSONObject castDeviceJson(Cast.Device d) throws Exception {
        JSONObject o = new JSONObject();
        o.put("name", d.name);
        o.put("host", d.host);
        o.put("location", d.location);
        o.put("controlUrl", d.controlUrl);
        if (!d.connControlUrl.isEmpty()) o.put("connControlUrl", d.connControlUrl);
        if (!d.renderingControlUrl.isEmpty()) o.put("renderingControlUrl", d.renderingControlUrl);
        if (!d.udn.isEmpty()) o.put("udn", d.udn);
        o.put("type", d.type);
        o.put("kind", d.kind);
        o.put("provider", "dlna");
        o.put("id", d.udn.isEmpty() ? d.host + ":" + d.location.hashCode() : d.udn);
        o.put("canVolume", !d.renderingControlUrl.isEmpty());
        return o;
    }

    private static JSONObject dlnaForXiaomi(JSONObject dev) {
        if (dev == null) return null;
        JSONObject inline = dev.optJSONObject("dlna");
        if (inline != null && !inline.optString("controlUrl", "").isEmpty()) return inline;
        String id = dev.optString("deviceId", dev.optString("id", ""));
        String key = normUdn(id);
        if (key.isEmpty()) return null;
        JSONObject cached = XIAOMI_DLNA.get(key);
        if (cached != null && !cached.optString("controlUrl", "").isEmpty()) return cached;
        try {
            List<Cast.Device> list = Cast.discover(1800);
            for (Cast.Device cd : list) {
                if (!"dlna".equals(cd.kind) || cd.controlUrl.isEmpty()) continue;
                String uk = normUdn(cd.udn);
                if (uk.isEmpty()) continue;
                if (uk.equals(key) || key.endsWith(uk) || uk.endsWith(key)) {
                    JSONObject o = castDeviceJson(cd);
                    XIAOMI_DLNA.put(key, o);
                    return o;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static JSONObject dlnaControl(JSONObject dl, String action, JSONObject body) throws Exception {
        Cast.Device d = Cast.fromJson(dl);
        if (d.controlUrl.isEmpty()) return MusicLibrary.err("device_invalid", "DLNA 设备缺少 controlUrl");
        switch (action) {
            case "pause":
                return Cast.pause(d);
            case "resume":
            case "play":
                return Cast.resume(d);
            case "stop":
                return Cast.stop(d);
            case "seek":
                return Cast.seek(d, Math.max(0, body.optInt("seconds", 0)));
            case "volume":
                return Cast.setVolume(d, body.optInt("volume", 0));
            case "getVolume":
                return Cast.getVolume(d);
            case "status":
                return Cast.status(d);
            default:
                return MusicLibrary.err("action_unknown", "不支持的操作：" + action);
        }
    }

    private static JSONObject dlnaStatus(JSONObject dl) throws Exception {
        Cast.Device d = Cast.fromJson(dl);
        if (d.controlUrl.isEmpty()) return MusicLibrary.err("device_invalid", "DLNA 设备缺少 controlUrl");
        JSONObject st = Cast.status(d);
        if (!d.renderingControlUrl.isEmpty()) {
            try {
                JSONObject v = Cast.getVolume(d);
                if (v.optBoolean("ok", false) && v.has("volume")) st.put("volume", v.optInt("volume", 0));
            } catch (Exception ignored) {
            }
        }
        return st;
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
            if ("/api/speaker/providers".equals(path)) {
                send(ex, providers());
                return;
            }
            if ("/api/speaker/discover".equals(path)) {
                send(ex, discover(ex));
                return;
            }
            if ("/api/speaker/play".equals(path)) {
                requirePost(method);
                send(ex, play(Api.readJson(ex)));
                return;
            }
            if ("/api/speaker/control".equals(path)) {
                requirePost(method);
                send(ex, control(Api.readJson(ex)));
                return;
            }
            if ("/api/speaker/status".equals(path)) {
                send(ex, status(Api.readJson(ex)));
                return;
            }
            if ("/api/speaker/xiaomi/status".equals(path)) {
                send(ex, SpeakerXiaomi.status());
                return;
            }
            if ("/api/speaker/xiaomi/qr".equals(path)) {
                requirePost(method);
                send(ex, new JSONObject().put("ok", true).put("login", SpeakerXiaomi.startQr()));
                return;
            }
            if ("/api/speaker/xiaomi/logout".equals(path)) {
                requirePost(method);
                send(ex, SpeakerXiaomi.logout());
                return;
            }
            if ("/api/speaker/xiaomi/devices".equals(path)) {
                send(ex, xiaomiDevices());
                return;
            }
            if ("/api/speaker/diag".equals(path)) {
                send(ex, diag());
                return;
            }
            if ("/api/speaker/audio".equals(path)) {
                SpeakerAudio.serve(ex, Api.q(ex, "id"));
                return;
            }
            if ("/api/speaker/config".equals(path)) {
                if ("POST".equalsIgnoreCase(method)) {
                    JSONObject b = Api.readJson(ex);
                    if (b.has("lanIp")) CastLan.setConfiguredIp(b.optString("lanIp", ""));
                    if (b.has("audioMode")) SpeakerAudio.setAudioMode(b.optString("audioMode", "auto"));
                }
                send(ex, configState());
                return;
            }
            if ("/api/speaker/voice/status".equals(path)) {
                SpeakerVoice.start();
                send(ex, SpeakerVoice.status());
                return;
            }
            if ("/api/speaker/voice/config".equals(path)) {
                requirePost(method);
                JSONObject b = Api.readJson(ex);
                send(ex, SpeakerVoice.setEnabled(b.optBoolean("enabled", true)));
                return;
            }
            if ("/api/speaker/voice/state".equals(path)) {
                requirePost(method);
                send(ex, SpeakerVoice.updateFrontState(Api.readJson(ex)));
                return;
            }
            if ("/api/speaker/voice/events".equals(path)) {
                send(ex, SpeakerVoice.events());
                return;
            }
            if ("/api/speaker/voice/ack".equals(path)) {
                requirePost(method);
                JSONObject b = Api.readJson(ex);
                send(ex, SpeakerVoice.ack(b.optLong("id", -1L), b.optBoolean("ok", true), b.optString("result", "")));
                return;
            }
            if ("/api/speaker/voice/speak".equals(path)) {
                requirePost(method);
                JSONObject b = Api.readJson(ex);
                send(ex, SpeakerVoice.speak(b.optJSONObject("device"), b.optString("text", "")));
                return;
            }
            if ("/api/speaker/voice/history/clear".equals(path)) {
                requirePost(method);
                send(ex, SpeakerVoice.clearHistory());
                return;
            }
            send(ex, 404, MusicLibrary.err("not_found", "api not found"));
        } catch (Exception e) {
            MusicLog.warn("speaker", "api error path=" + path + " " + e.getMessage());
            JSONObject err = MusicLibrary.err("speaker_error", e.getMessage() == null ? "音响操作失败" : e.getMessage());
            send(ex, 200, err);
        }
    }

    // ------------------------------------------------------------ providers / discover

    private static JSONObject providers() throws Exception {
        JSONObject x = SpeakerXiaomi.status();
        JSONArray arr = new JSONArray();
        arr.put(new JSONObject()
                .put("id", "local")
                .put("name", "本机播放")
                .put("available", true)
                .put("description", "使用当前设备的扬声器/耳机播放"));
        arr.put(new JSONObject()
                .put("id", "dlna")
                .put("name", "DLNA / UPnP 音响")
                .put("available", true)
                .put("description", "同一局域网自动发现电视、功放、回音壁和网络音响，免登录直接推送"));
        JSONObject xp = new JSONObject()
                .put("id", "xiaomi")
                .put("name", "小爱音箱")
                .put("available", true)
                .put("loggedIn", x.optBoolean("loggedIn", false))
                .put("description", "米家扫码登录后推送音乐到小爱音箱，支持常见小爱型号");
        arr.put(xp);
        SpeakerPlugins.appendProviders(arr);
        return new JSONObject()
                .put("ok", true)
                .put("providers", arr)
                .put("xiaomi", x)
                .put("plugins", SpeakerPlugins.info());
    }

    private static JSONObject discover(HttpExchange ex) throws Exception {
        Map<String, String> q = Api.query(ex);
        int timeout = 2500;
        try {
            timeout = Integer.parseInt(Api.trimToEmpty(q.get("timeout")));
        } catch (Exception ignored) {
        }
        timeout = Math.min(6000, Math.max(800, timeout));
        JSONObject out = new JSONObject();
        JSONArray devices = new JSONArray();
        JSONArray errors = new JSONArray();

        long t0 = System.currentTimeMillis();
        Map<String, JSONObject> dlnaByKey = new HashMap<String, JSONObject>();
        try {
            List<Cast.Device> list = Cast.discover(timeout);
            for (Cast.Device d : list) {
                if (!"dlna".equals(d.kind) || d.controlUrl.isEmpty()) continue;
                JSONObject o = castDeviceJson(d);
                if (!d.udn.isEmpty()) dlnaByKey.put(normUdn(d.udn), o);
                devices.put(o);
            }
        } catch (Exception e) {
            errors.put("DLNA 发现失败：" + e.getMessage());
        }

        JSONObject x = SpeakerXiaomi.status();
        if (x.optBoolean("loggedIn", false)) {
            try {
                JSONArray xd = SpeakerXiaomi.devices(false);
                for (int i = 0; i < xd.length(); i++) {
                    JSONObject d = xd.optJSONObject(i);
                    if (d == null) continue;
                    String key = normUdn(d.optString("deviceId", d.optString("id", "")));
                    JSONObject dl = key.isEmpty() ? null : dlnaByKey.get(key);
                    if (dl != null) {
                        d.put("dlna", dl);
                        XIAOMI_DLNA.put(key, dl);
                    }
                    devices.put(d);
                }
            } catch (Exception e) {
                errors.put("小爱设备列表失败：" + e.getMessage());
            }
        }

        // 外置音响插件（policy.speakerRuntime）：任何通过 Meow sidecar 插件接入的生态都在这里汇总。
        try {
            JSONArray pd = SpeakerPlugins.discover(timeout);
            for (int i = 0; i < pd.length(); i++) {
                JSONObject d = pd.optJSONObject(i);
                if (d != null) devices.put(d);
            }
        } catch (Exception e) {
            errors.put("音响插件发现失败：" + e.getMessage());
        }
        out.put("ok", true);
        out.put("devices", devices);
        out.put("errors", errors);
        out.put("xiaomiLoggedIn", x.optBoolean("loggedIn", false));
        out.put("plugins", SpeakerPlugins.info());
        out.put("elapsedMs", System.currentTimeMillis() - t0);
        return out;
    }

    // ------------------------------------------------------------ play / control / status

    /**
     * 推一首歌到音响。track 是前端当前可播放曲目描述（本地：id/streamUrl；在线：platform/remoteId/
     * resolvedUrl 等），服务端重新解析并生成局域网令牌流地址。
     */
    private static JSONObject play(JSONObject body) throws Exception {
        JSONObject dev = body.optJSONObject("device");
        JSONObject track = body.optJSONObject("track");
        if (dev == null) return MusicLibrary.err("device_missing", "缺少输出设备");
        if (track == null) return MusicLibrary.err("track_missing", "缺少要播放的曲目");
        String provider = dev.optString("provider", "dlna");
        String title = track.optString("title", track.optString("name", ""));
        String artist = artistOf(track);
        if (title.isEmpty()) title = "Meow Music";
        long t0 = System.currentTimeMillis();
        String peer = "dlna".equals(provider) ? dev.optString("host", "") : "";
        if (SpeakerPlugins.isPluginProvider(provider)) {
            peer = dev.optString("lanHost", dev.optString("host", ""));
        }
        StreamInfo stream = buildStream(track, peer);
        if (!isOnlineTrack(track)) stream = maybeCompatStream(track, stream, peer);
        // 对齐 xiaomusic 的「极速探路」：先确认音响要拉的地址真的可读，避免把死链/不可达 LAN 地址
        // 推给音箱后静默不响（用户看到一直"播放中"）。在线直链失效时强制服务端重新解析一次。
        if (!probeStream(stream.url)) {
            if (isOnlineTrack(track) && !track.optString("resolvedUrl", "").isEmpty()) {
                JSONObject fresh = new JSONObject(track.toString());
                fresh.remove("resolvedUrl");
                StreamInfo retry = buildStream(fresh, peer);
                if (probeStream(retry.url)) {
                    stream = retry;
                } else {
                    return MusicLibrary.err("stream_unreachable", "在线曲目解析地址无法拉流，请换一个音源或稍后重试");
                }
            } else {
                return MusicLibrary.err("stream_unreachable", "音响拉流地址不可达，请检查本机局域网地址、系统防火墙或曲目文件");
            }
        }

        JSONObject r;
        if (SpeakerPlugins.isPluginProvider(provider)) {
            r = SpeakerPlugins.play(dev, track, stream.url, stream.mime, title, artist);
        } else if ("dlna".equals(provider)) {
            Cast.Device d = Cast.fromJson(dev);
            if (d.controlUrl.isEmpty()) return MusicLibrary.err("device_invalid", "设备缺少 controlUrl，请重新扫描");
            if (!core.UrlSafety.isSafeMediaUrl(stream.url)) {
                return MusicLibrary.err("stream_denied", "生成的音频地址未通过本机安全校验");
            }
            r = Cast.playAudio(d, stream.url, title, artist, stream.mime);
        } else if ("xiaomi".equals(provider)) {
            String deviceId = dev.optString("deviceId", dev.optString("id", ""));
            r = null;
            JSONObject dl = dlnaForXiaomi(dev);
            if (dl != null) {
                try {
                    r = Cast.playAudio(Cast.fromJson(dl), stream.url, title, artist, stream.mime);
                } catch (Exception e) {
                    MusicLog.warn("speaker", "xiaomi dlna fallback: " + e.getMessage());
                    r = null;
                }
            }
            if (r == null || !r.optBoolean("ok", false)) {
                r = SpeakerXiaomi.play(deviceId, dev.optString("hardware", ""), stream.url, title);
                if (r != null && r.optBoolean("ok", false) && dl != null) r.put("via", "xiaomi");
            } else {
                r.put("via", "dlna");
            }
        } else {
            return MusicLibrary.err("provider_unknown", "不支持的音响类型：" + provider);
        }
        if (r == null) r = new JSONObject().put("ok", false).put("msg", "音响没有返回结果");
        if (r.optBoolean("ok", false)) {
            JSONObject session = new JSONObject();
            session.put("provider", provider);
            session.put("deviceName", dev.optString("name", ""));
            session.put("deviceId", dev.optString("udn", dev.optString("deviceId", dev.optString("id", ""))));
            session.put("title", title);
            session.put("artist", artist);
            session.put("mime", stream.mime);
            session.put("durationMs", track.optLong("durationMs", track.optLong("duration", 0L)));
            session.put("startedAt", System.currentTimeMillis());
            r.put("provider", provider);
            r.put("mime", stream.mime);
            r.put("title", title);
            MusicLog.info("speaker", "play ok provider=" + provider + " device=" + dev.optString("name", "")
                    + " title=" + title + " ms=" + (System.currentTimeMillis() - t0));
            MusicLog.count("speaker.play", true);
        } else {
            MusicLog.count("speaker.play", false);
            MusicLog.warn("speaker", "play failed provider=" + provider + " msg=" + r.optString("msg", ""));
        }
        return r;
    }

    private static JSONObject control(JSONObject body) throws Exception {
        JSONObject dev = body.optJSONObject("device");
        if (dev == null) return MusicLibrary.err("device_missing", "缺少输出设备");
        String provider = dev.optString("provider", "dlna");
        String action = body.optString("action", "status");
        if (SpeakerPlugins.isPluginProvider(provider)) {
            return SpeakerPlugins.control(dev, body);
        }
        if ("dlna".equals(provider)) {
            Cast.Device d = Cast.fromJson(dev);
            if (d.controlUrl.isEmpty()) return MusicLibrary.err("device_invalid", "设备缺少 controlUrl，请重新扫描");
            switch (action) {
                case "pause":
                    return Cast.pause(d);
                case "resume":
                case "play":
                    return Cast.resume(d);
                case "stop":
                    return Cast.stop(d);
                case "seek":
                    return Cast.seek(d, Math.max(0, body.optInt("seconds", 0)));
                case "volume":
                    return Cast.setVolume(d, body.optInt("volume", 0));
                case "getVolume":
                    return Cast.getVolume(d);
                case "status":
                    return Cast.status(d);
                default:
                    return MusicLibrary.err("action_unknown", "不支持的操作：" + action);
            }
        }
        if ("xiaomi".equals(provider)) {
            JSONObject dl = dlnaForXiaomi(dev);
            if (dl != null) return dlnaControl(dl, action, body);
            String id = dev.optString("deviceId", dev.optString("id", ""));
            switch (action) {
                case "pause":
                    return SpeakerXiaomi.pause(id);
                case "resume":
                case "play":
                    return SpeakerXiaomi.resume(id);
                case "stop":
                    return SpeakerXiaomi.stop(id);
                case "volume":
                    return SpeakerXiaomi.setVolume(id, body.optInt("volume", 0));
                case "seek":
                    return MusicLibrary.err("seek_unsupported", "小爱音箱不支持精确拖动进度，可在播放器切歌");
                case "status":
                    return SpeakerXiaomi.status(id);
                case "getVolume":
                    return SpeakerXiaomi.status(id);
                default:
                    return MusicLibrary.err("action_unknown", "不支持的操作：" + action);
            }
        }
        return MusicLibrary.err("provider_unknown", "不支持的音响类型：" + provider);
    }

    private static JSONObject status(JSONObject body) throws Exception {
        JSONObject dev = body.optJSONObject("device");
        if (dev == null) return MusicLibrary.err("device_missing", "缺少输出设备");
        String provider = dev.optString("provider", "dlna");
        if (SpeakerPlugins.isPluginProvider(provider)) {
            return SpeakerPlugins.status(dev);
        }
        if ("dlna".equals(provider)) {
            Cast.Device d = Cast.fromJson(dev);
            if (d.controlUrl.isEmpty()) return MusicLibrary.err("device_invalid", "设备缺少 controlUrl，请重新扫描");
            JSONObject st = Cast.status(d);
            if (!d.renderingControlUrl.isEmpty()) {
                try {
                    JSONObject v = Cast.getVolume(d);
                    if (v.optBoolean("ok", false) && v.has("volume")) st.put("volume", v.optInt("volume", 0));
                } catch (Exception ignored) {
                }
            }
            return st;
        }
        if ("xiaomi".equals(provider)) {
            JSONObject dl = dlnaForXiaomi(dev);
            if (dl != null) return dlnaStatus(dl);
            String id = dev.optString("deviceId", dev.optString("id", ""));
            return SpeakerXiaomi.status(id);
        }
        return MusicLibrary.err("provider_unknown", "不支持的音响类型：" + provider);
    }

    private static JSONObject xiaomiDevices() throws Exception {
        JSONObject st = SpeakerXiaomi.status();
        if (!st.optBoolean("loggedIn", false)) {
            return new JSONObject()
                    .put("ok", false)
                    .put("needLogin", true)
                    .put("code", "xiaomi_not_logged_in")
                    .put("msg", "尚未连接米家账号，请先扫码登录")
                    .put("devices", new JSONArray())
                    .put("login", st.optJSONObject("login"));
        }
        JSONArray list = SpeakerXiaomi.devices(true);
        return new JSONObject().put("ok", true).put("devices", list).put("count", list.length());
    }

    private static JSONObject diag() throws Exception {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("lan", CastLan.info(""));
        out.put("speakerPlugins", SpeakerPlugins.info());
        out.put("xiaomi", SpeakerXiaomi.status());
        JSONArray xd = new JSONArray();
        if (out.getJSONObject("xiaomi").optBoolean("loggedIn", false)) {
            try {
                xd = SpeakerXiaomi.devices(false);
            } catch (Exception e) {
                out.put("xiaomiError", e.getMessage());
            }
        }
        out.put("xiaomiDevices", xd);
        return out;
    }

    // ------------------------------------------------------------ 音频流地址

    private static final class StreamInfo {
        String url = "";
        String mime = "audio/mpeg";
    }

    /**
     * 构造音响能直接拉取的 LAN 地址：
     * 本地文件走只读 {@code /api/music/stream?id=}；在线曲目重新解析后走已有代理
     * {@code /api/proxy/stream?url=}，两者都带 CastLan 的一次性进程令牌 ct。
     */
    private static JSONObject configState() throws Exception {
        JSONObject out = CastLan.info("");
        out.put("ok", true);
        out.put("audioMode", SpeakerAudio.audioMode());
        out.put("ffmpegAvailable", !core.Transcode.ffmpegPath().isEmpty());
        return out;
    }

    /**
     * 用户开启「兼容转码 MP3」时，本地非 MP3 曲目先转成缓存 MP3，再通过 /api/speaker/audio 提供。
     * 在线曲目暂不转码（代理流带鉴权/格式多样）。
     */
    private static StreamInfo maybeCompatStream(JSONObject track, StreamInfo current, String peerHost) throws Exception {
        if (!"mp3".equals(SpeakerAudio.audioMode())) return current;
        String id = track.optString("id", "");
        if (id.isEmpty()) return current;
        JSONObject local = MusicLibrary.findTrack(id);
        if (local == null) return current;
        File src = MusicLibrary.resolveTrackFile(local);
        if (src == null || !src.isFile()) return current;
        String ext = local.optString("ext", extOf(src.getName())).toLowerCase();
        if ("mp3".equals(ext)) return current;
        SpeakerAudio.ensureMp3(local, src);
        StreamInfo si = new StreamInfo();
        si.mime = "audio/mpeg";
        si.url = CastLan.lanUrl(peerHost, "/api/speaker/audio?id=" + URLEncoder.encode(id, "UTF-8"));
        if (si.url.isEmpty()) throw new Exception("无法生成本机局域网地址（LAN 旁路未启动）");
        return si;
    }

    private static boolean isOnlineTrack(JSONObject track) {
        return track.optBoolean("online", false)
                || (!track.optString("platform", "").isEmpty() && track.optString("streamUrl", "").isEmpty());
    }

    /**
     * 直连本机局域网流做一次 Range 0-0 探路；绕过系统代理，只判断 HTTP 200/206。
     * 不读响应体，拿到状态码即断开，避免把整首歌拉一遍。
     */
    private static boolean probeStream(String url) {
        if (url == null || url.isEmpty()) return false;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Range", "bytes=0-0");
            c.setRequestProperty("User-Agent", "MeowSpeakerProbe/1.0");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            return code == 200 || code == 206;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static StreamInfo buildStream(JSONObject track, String peerHost) throws Exception {
        StreamInfo si = new StreamInfo();
        boolean online = isOnlineTrack(track);
        if (!online) {
            String id = track.optString("id", "");
            if (id.isEmpty()) throw new Exception("本地曲目缺少 id");
            JSONObject local = MusicLibrary.findTrack(id);
            if (local == null) throw new Exception("本地曲目不存在或尚未扫描入库");
            File f = MusicLibrary.resolveTrackFile(local);
            if (f == null || !f.isFile()) throw new Exception("本地曲目文件不存在：" + id);
            String ext = local.optString("ext", extOf(f.getName()));
            si.mime = mimeFor(ext, "");
            // 小爱 LX06 实测会把不带扩展名的流地址判成"播放中"但不出声；路径带 .mp3/.flac
            // 等扩展名后再交给音箱，实际读取仍按 id 走同一 streamTrack。
            String safeExt = ext == null ? "" : ext.replaceAll("[^A-Za-z0-9]", "");
            if (safeExt.isEmpty()) safeExt = "mp3";
            String safeId = id.replaceAll("[^A-Za-z0-9_-]", "_");
            String path = "/api/music/stream/" + safeId + "." + safeExt + "?id=" + URLEncoder.encode(id, "UTF-8");
            si.url = CastLan.lanUrl(peerHost, path);
            if (si.url.isEmpty()) throw new Exception("无法生成本机局域网地址（LAN 旁路未启动）");
            return si;
        }

        String resolved = track.optString("resolvedUrl", "");
        if (resolved.isEmpty() || !(resolved.startsWith("http://") || resolved.startsWith("https://"))) {
            JSONObject req = new JSONObject(track.toString());
            JSONObject r = MusicLx.resolve(req);
            if (!r.optBoolean("ok", false)) {
                throw new Exception("在线曲目解析失败：" + r.optString("msg", "没有可用的解析源"));
            }
            resolved = r.optString("url", "");
        }
        if (resolved.isEmpty()) throw new Exception("在线曲目没有可用播放地址");
        String ext = track.optString("resolvedExt", track.optString("ext", ""));
        String format = track.optString("format", track.optString("streamFormat", ""));
        String probe = (resolved + " " + format).toLowerCase();
        if (probe.contains(".m3u8") || probe.contains("dash") || probe.contains("hls")) {
            throw new Exception("当前在线曲目解析结果是视频/HLS 流，音响插件只支持音频直链；可先下载到本地曲库再投送");
        }
        si.mime = mimeFor(ext, format.isEmpty() ? extOf(urlPath(resolved)) : format);
        if ("mp3".equals(SpeakerAudio.audioMode()) && !"audio/mpeg".equalsIgnoreCase(si.mime)) {
            String key = SpeakerAudio.ensureMp3Url(track, resolved);
            si.mime = "audio/mpeg";
            si.url = CastLan.lanUrl(peerHost, "/api/speaker/audio?id=" + URLEncoder.encode(key, "UTF-8"));
            if (si.url.isEmpty()) throw new Exception("无法生成本机局域网地址（LAN 旁路未启动）");
            return si;
        }
        StringBuilder path = new StringBuilder("/api/proxy/stream?url=")
                .append(URLEncoder.encode(resolved, "UTF-8"));
        String referer = refererFor(track.optString("platform", ""));
        if (!referer.isEmpty()) path.append("&referer=").append(URLEncoder.encode(referer, "UTF-8"));
        si.url = CastLan.lanUrl(peerHost, path.toString());
        if (si.url.isEmpty()) throw new Exception("无法生成本机局域网地址（LAN 旁路未启动）");
        return si;
    }

    private static String artistOf(JSONObject t) {
        String a = t.optString("artist", "");
        if (!a.isEmpty()) return a;
        JSONArray arr = t.optJSONArray("artists");
        if (arr != null && arr.length() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "");
                if (s.isEmpty()) continue;
                if (sb.length() > 0) sb.append(" / ");
                sb.append(s);
            }
            return sb.toString();
        }
        return "";
    }

    private static String urlPath(String url) {
        try {
            String p = new java.net.URL(url).getPath();
            return p == null ? "" : p;
        } catch (Exception e) {
            int q = url.indexOf('?');
            return q < 0 ? url : url.substring(0, q);
        }
    }

    private static String extOf(String nameOrUrl) {
        if (nameOrUrl == null) return "";
        String s = nameOrUrl;
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        int dot = s.lastIndexOf('.');
        return dot >= 0 ? s.substring(dot + 1).toLowerCase() : "";
    }

    private static String mimeFor(String ext, String fallbackUrlOrFormat) {
        String e = ext == null ? "" : ext.toLowerCase();
        if (e.isEmpty()) e = extOf(fallbackUrlOrFormat);
        switch (e) {
            case "mp3":
                return "audio/mpeg";
            case "flac":
                return "audio/flac";
            case "wav":
            case "wave":
                return "audio/wav";
            case "m4a":
            case "mp4":
            case "aac":
                return "audio/mp4";
            case "ogg":
            case "opus":
                return "audio/ogg";
            case "ape":
                return "audio/x-ape";
            case "wma":
                return "audio/x-ms-wma";
            default:
                return "audio/mpeg";
        }
    }

    private static String refererFor(String platform) {
        switch (platform == null ? "" : platform) {
            case "wy":
                return "https://music.163.com/";
            case "tx":
                return "https://y.qq.com/";
            case "kw":
                return "https://www.kuwo.cn/";
            case "kg":
                return "https://www.kugou.com/";
            case "mg":
                return "https://music.migu.cn/";
            case "bili":
                return "https://www.bilibili.com/";
            default:
                return "";
        }
    }

    // ------------------------------------------------------------ 响应工具

    private static void requirePost(String method) throws Exception {
        if (!"POST".equalsIgnoreCase(method)) {
            throw new Exception("该接口需要 POST");
        }
    }

    private static void send(HttpExchange ex, JSONObject o) throws Exception {
        Api.cors(ex);
        Api.sendJson(ex, 200, o.toString());
    }

    private static void send(HttpExchange ex, int code, JSONObject o) throws Exception {
        Api.cors(ex);
        Api.sendJson(ex, code, o.toString());
    }
}
