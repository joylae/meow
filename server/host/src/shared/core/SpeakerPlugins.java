package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 外置音响插件桥（对齐 Meow 现有 sidecar 插件体系的轻量协议）。
 *
 * <p>参照 drpy 运行时：插件 manifest 用 {@code inject} 把自身地址写进
 * {@code policy.json} 的 {@code speakerRuntime}（也支持环境变量
 * {@code MEOW_SPEAKER_RUNTIME}，方便 Docker/fpk/TV 侧挂独立服务）。宿主只负责：
 * <ul>
 *   <li>发现：{@code GET /providers}、{@code GET /discover?timeout=}</li>
 *   <li>推流：{@code POST /play}，请求体带宿主生成的局域网流地址 {@code streamUrl} 与 MIME；</li>
 *   <li>控制：{@code POST /control}、{@code POST /status}；</li>
 *   <li>健康：{@code GET /health}。</li>
 * </ul>
 * 插件设备在宿主的 {@code provider} 字段统一为 {@code plugin:<插件内provider>}，
 * 转发前会还原成插件自己的 provider 值。协议细节见
 * {@code site/docs/dev/speaker-plugin.md}。
 */
public final class SpeakerPlugins {

    private SpeakerPlugins() {
    }

    private static final String PREFIX = "plugin:";

    /** policy 的 speakerRuntime 或环境变量；没有配置返回空串。 */
    public static String runtimeUrl() {
        String url = "";
        try {
            String raw = DataPaths.read("policy.json");
            if (raw != null && !raw.trim().isEmpty()) {
                url = new JSONObject(raw).optString("speakerRuntime", "").trim();
            }
        } catch (Exception ignored) {
        }
        if (url.isEmpty()) {
            String env = System.getenv("MEOW_SPEAKER_RUNTIME");
            if (env != null) url = env.trim();
        }
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return "";
        return url;
    }

    public static boolean isPluginProvider(String provider) {
        return provider != null && provider.startsWith(PREFIX);
    }

    public static JSONObject info() throws Exception {
        JSONObject o = new JSONObject();
        String base = runtimeUrl();
        o.put("configured", !base.isEmpty());
        o.put("url", base);
        if (base.isEmpty()) {
            o.put("reachable", false);
            return o;
        }
        try {
            JSONObject h = get(base + "/health", 1500);
            o.put("reachable", h != null);
            if (h != null && h.has("providers")) o.put("providers", h.optJSONArray("providers"));
        } catch (Exception e) {
            o.put("reachable", false);
            o.put("lastError", e.getMessage());
        }
        return o;
    }

    /** 把插件声明的 provider 追加到内置 provider 列表。 */
    public static void appendProviders(JSONArray out) {
        String base = runtimeUrl();
        if (base.isEmpty()) return;
        try {
            JSONObject r = get(base + "/providers", 1800);
            if (r == null) return;
            JSONArray ps = r.optJSONArray("providers");
            if (ps == null) return;
            for (int i = 0; i < ps.length(); i++) {
                JSONObject p = ps.optJSONObject(i);
                if (p == null) continue;
                String raw = p.optString("id", "");
                if (raw.isEmpty()) continue;
                JSONObject o = new JSONObject(p.toString());
                o.put("pluginProvider", raw);
                o.put("provider", raw);
                o.put("id", PREFIX + raw);
                o.put("plugin", true);
                if (o.optString("name", "").isEmpty()) o.put("name", raw);
                out.put(o);
            }
        } catch (Exception ignored) {
        }
    }

    /** 返回插件设备列表；失败抛异常，由 SpeakerRoutes 记进 discover errors。 */
    public static JSONArray discover(int timeoutMs) throws Exception {
        String base = runtimeUrl();
        if (base.isEmpty()) return new JSONArray();
        JSONObject r = get(base + "/discover?timeout=" + Math.max(800, timeoutMs), timeoutMs + 2000);
        if (r == null || !r.optBoolean("ok", true)) {
            throw new Exception(r == null ? "插件无响应" : r.optString("msg", "插件发现失败"));
        }
        JSONArray arr = r.optJSONArray("devices");
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject d = arr.optJSONObject(i);
            if (d == null) continue;
            JSONObject o = new JSONObject(d.toString());
            String raw = o.optString("provider", "default");
            if (raw.isEmpty()) raw = "default";
            o.put("pluginProvider", raw);
            o.put("provider", PREFIX + raw);
            o.put("providerName", o.optString("providerName", ""));
            o.put("plugin", true);
            if (o.optString("id", "").isEmpty()) o.put("id", raw + ":" + o.optString("name", String.valueOf(i)));
            out.put(o);
        }
        return out;
    }

    public static JSONObject play(JSONObject device, JSONObject track, String streamUrl, String mime,
                                  String title, String artist) throws Exception {
        String base = requireBase();
        JSONObject body = new JSONObject();
        body.put("device", rawDevice(device));
        body.put("track", track == null ? new JSONObject() : track);
        body.put("streamUrl", streamUrl == null ? "" : streamUrl);
        body.put("mime", mime == null ? "" : mime);
        body.put("title", title == null ? "" : title);
        body.put("artist", artist == null ? "" : artist);
        JSONObject r = post(base + "/play", body, 12000);
        return r == null ? err("speaker_plugin_timeout", "音响插件没有响应") : r;
    }

    public static JSONObject control(JSONObject device, JSONObject body) throws Exception {
        String base = requireBase();
        JSONObject req = new JSONObject(body == null ? "{}" : body.toString());
        req.put("device", rawDevice(device));
        JSONObject r = post(base + "/control", req, 12000);
        return r == null ? err("speaker_plugin_timeout", "音响插件没有响应") : r;
    }

    public static JSONObject status(JSONObject device) throws Exception {
        String base = requireBase();
        JSONObject req = new JSONObject();
        req.put("device", rawDevice(device));
        JSONObject r = post(base + "/status", req, 8000);
        return r == null ? err("speaker_plugin_timeout", "音响插件没有响应") : r;
    }

    private static String requireBase() throws Exception {
        String base = runtimeUrl();
        if (base.isEmpty()) throw new Exception("未配置外置音响插件（policy.speakerRuntime）");
        return base;
    }

    /** 去掉宿主的 plugin: 前缀，让插件看到自己的 provider。 */
    private static JSONObject rawDevice(JSONObject device) throws Exception {
        JSONObject d = new JSONObject(device == null ? "{}" : device.toString());
        String provider = d.optString("provider", "");
        if (provider.startsWith(PREFIX)) d.put("provider", provider.substring(PREFIX.length()));
        d.remove("plugin");
        d.remove("providerName");
        return d;
    }

    private static JSONObject err(String code, String msg) throws Exception {
        return new JSONObject().put("ok", false).put("code", code).put("msg", msg);
    }

    // ------------------------------------------------------------ 最小 HTTP（本地插件直连，不走系统代理）

    private static JSONObject get(String url, int timeoutMs) throws Exception {
        return request("GET", url, null, timeoutMs);
    }

    private static JSONObject post(String url, JSONObject body, int timeoutMs) throws Exception {
        return request("POST", url, body == null ? "{}" : body.toString(), timeoutMs);
    }

    private static JSONObject request(String method, String url, String body, int timeoutMs) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
            c.setRequestMethod(method);
            c.setConnectTimeout(1500);
            c.setReadTimeout(timeoutMs > 0 ? timeoutMs : 5000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "MeowSpeakerPlugin/1.0");
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(bytes.length);
                OutputStream os = c.getOutputStream();
                os.write(bytes);
                os.close();
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = in.read(buf)) != -1 && total < 1024 * 1024) {
                bos.write(buf, 0, n);
                total += n;
            }
            in.close();
            if (code < 200 || code >= 400) return null;
            String text = new String(bos.toByteArray(), StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) return new JSONObject();
            return new JSONObject(text);
        } catch (Exception e) {
            throw e;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
