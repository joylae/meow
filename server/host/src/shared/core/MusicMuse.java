package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.zip.GZIPInputStream;
import javax.crypto.Cipher;

/**
 * 麦动 KTV「点歌机」Muse 曲库 + 视频地址解析（可选源）。
 *
 * <p>曲库来自官方 Muse 目录（resources/muse-catalog.tsv.gz，最多 45 万首热门曲目，
 * 字段：tid、歌名、歌手、语种、拼音首字母）；真正播放时按 musicno(tid) 调点歌机
 * 的 /i.php + /music/do.php 换取 .ts 视频地址。没有静态视频 URL，服务器地址与风控
 * 都可能变化，所以这里按“可选来源”处理：关闭时完全不加载索引。
 */
public final class MusicMuse {
    private static final String CFG_FILE = "music-muse.json";
    private static final String RESOURCE = "/muse-catalog.tsv.gz";
    private static final String APP_ID = "d4eeacc6cec3434fbc8c41608a3056a0";
    private static final String APP_KEY = "024210cba40d4385a93e6c2d3249bfb5";
    private static final String SDK_KEY = "19042303a8374f67ae3fe1e25c97936f";
    private static final String VN = "4.100.5.11121504";
    private static final String VER = "4";
    private static final String[] HOSTS = {
            "http://e.ac19.cn",
            "http://zk.ktv1.top:6677",
            "http://w.w345.my"
    };
    private static final long TOKEN_TTL_MS = 8 * 60 * 1000L;

    private static final Object LOCK = new Object();
    private static volatile boolean loaded = false;
    private static int[] tids = new int[0];
    private static String[] names = new String[0];
    private static String[] artistsArr = new String[0];
    private static String[] langs = new String[0];
    private static String[] caps = new String[0];
    private static int count = 0;
    private static String loadError = "";

    private static final Map<String, String[]> TOKEN_CACHE = new HashMap<>();
    private static String deviceMac = "";
    private static String deviceSn = "";

    private MusicMuse() {}

    public static boolean enabled() {
        try {
            JSONObject o = new JSONObject(DataPaths.read(CFG_FILE) == null ? "{}" : DataPaths.read(CFG_FILE));
            return o.optBoolean("enabled", false);
        } catch (Exception e) {
            return false;
        }
    }

    public static JSONObject setEnabled(boolean on) throws Exception {
        JSONObject o;
        try {
            o = new JSONObject(DataPaths.read(CFG_FILE) == null ? "{}" : DataPaths.read(CFG_FILE));
        } catch (Exception e) {
            o = new JSONObject();
        }
        o.put("enabled", on);
        o.put("updatedAt", System.currentTimeMillis());
        DataPaths.write(CFG_FILE, o.toString());
        return status();
    }

    public static JSONObject status() throws Exception {
        boolean on = enabled();
        if (on) ensureLoaded();
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("name", "点歌机曲库（麦动 Muse）");
        o.put("enabled", on);
        o.put("loaded", loaded);
        o.put("count", count);
        o.put("error", loadError);
        o.put("fallbackHost", HOSTS[0]);
        return o;
    }

    private static synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        long t0 = System.currentTimeMillis();
        InputStream raw = MusicMuse.class.getResourceAsStream(RESOURCE);
        if (raw == null) {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            if (cl != null) raw = cl.getResourceAsStream(RESOURCE.substring(1));
        }
        if (raw == null) {
            loadError = "未找到内置曲库索引资源";
            MusicLog.warn("muse", "catalog resource missing");
            return;
        }
        List<Integer> tidList = new ArrayList<>(500000);
        List<String> nameList = new ArrayList<>(500000);
        List<String> artistList = new ArrayList<>(500000);
        List<String> langList = new ArrayList<>(500000);
        List<String> capList = new ArrayList<>(500000);
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new GZIPInputStream(raw), StandardCharsets.UTF_8), 1 << 16)) {
            String line;
            while ((line = br.readLine()) != null) {
                int a = line.indexOf('\t');
                if (a <= 0) continue;
                int b = line.indexOf('\t', a + 1);
                if (b < 0) continue;
                int c = line.indexOf('\t', b + 1);
                int d = c < 0 ? -1 : line.indexOf('\t', c + 1);
                String tidStr = line.substring(0, a);
                int tid;
                try {
                    tid = Integer.parseInt(tidStr.trim());
                } catch (Exception ex) {
                    continue;
                }
                String name = line.substring(a + 1, b);
                String artists = c < 0 ? line.substring(b + 1) : line.substring(b + 1, c);
                String lang = c < 0 ? "" : (d < 0 ? line.substring(c + 1) : line.substring(c + 1, d));
                String cap = d < 0 ? "" : line.substring(d + 1);
                tidList.add(tid);
                nameList.add(name);
                artistList.add(artists);
                langList.add(lang);
                capList.add(cap);
            }
        } catch (Exception e) {
            loadError = "曲库索引读取失败：" + e.getMessage();
            MusicLog.warn("muse", "catalog load failed: " + e.getMessage());
            return;
        }
        count = tidList.size();
        tids = new int[count];
        names = nameList.toArray(new String[0]);
        artistsArr = artistList.toArray(new String[0]);
        langs = langList.toArray(new String[0]);
        caps = capList.toArray(new String[0]);
        for (int i = 0; i < count; i++) tids[i] = tidList.get(i);
        loadError = "";
        MusicLog.info("muse", "catalog loaded count=" + count + " ms=" + (System.currentTimeMillis() - t0));
    }

    private static JSONObject item(int idx) throws Exception {
        JSONObject o = new JSONObject();
        String tid = String.valueOf(tids[idx]);
        String title = names[idx];
        String artists = artistsArr[idx];
        JSONArray ar = new JSONArray();
        if (artists != null && !artists.isEmpty()) {
            for (String s : artists.split("/")) {
                String x = s.trim();
                if (!x.isEmpty() && !"佚名".equals(x)) ar.put(x);
            }
        }
        o.put("id", "muse:" + tid);
        o.put("platform", "muse");
        o.put("remoteId", tid);
        o.put("title", title);
        o.put("artists", ar);
        o.put("album", "");
        o.put("coverUrl", "");
        o.put("durationMs", 0);
        o.put("mediaKind", "mv");
        o.put("source", "muse");
        o.put("sourceLabel", "点歌机视频");
        o.put("lxCapable", false);
        o.put("lang", langs[idx] == null ? "" : langs[idx]);
        JSONObject extra = new JSONObject();
        extra.put("tid", tid);
        o.put("extra", extra);
        JSONObject ktv = new JSONObject();
        ktv.put("mediaKind", "mv");
        ktv.put("vocalMode", "mixed");
        ktv.put("vocalEffect", true);
        o.put("ktv", ktv);
        return o;
    }

    public static JSONArray hot(int limit) throws Exception {
        return hot(limit, "");
    }

    public static JSONArray hot(int limit, String lang) throws Exception {
        if (!enabled()) return new JSONArray();
        ensureLoaded();
        JSONArray out = new JSONArray();
        String wantLang = lang == null ? "" : lang.trim();
        for (int i = 0; i < count && out.length() < Math.max(0, limit); i++) {
            if (!wantLang.isEmpty() && !wantLang.equals(langs[i])) continue;
            out.put(item(i));
        }
        return out;
    }

    public static JSONArray search(String keyword, int limit) throws Exception {
        return search(keyword, limit, "");
    }

    public static JSONArray search(String keyword, int limit, String lang) throws Exception {
        if (!enabled()) return new JSONArray();
        ensureLoaded();
        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        if (kw.isEmpty()) return hot(limit, lang);
        ensureLoaded();
        String wantLang = lang == null ? "" : lang.trim();
        String[] tokens = kw.split("\\s+");
        int max = Math.max(1, Math.min(limit, 40));
        final class Hit {
            int idx;
            int score;
            Hit(int idx, int score) { this.idx = idx; this.score = score; }
        }
        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (!wantLang.isEmpty() && !wantLang.equals(langs[i])) continue;
            String name = names[i] == null ? "" : names[i].toLowerCase(Locale.ROOT);
            String artist = artistsArr[i] == null ? "" : artistsArr[i].toLowerCase(Locale.ROOT);
            String cap = caps[i] == null ? "" : caps[i].toLowerCase(Locale.ROOT);
            boolean ok = true;
            int score = 0;
            for (String t : tokens) {
                if (t.isEmpty()) continue;
                int ns = name.indexOf(t);
                int as = artist.indexOf(t);
                int cs = cap.indexOf(t);
                if (ns < 0 && as < 0 && cs < 0) { ok = false; break; }
                if (ns == 0) score += 90;
                else if (ns > 0) score += 55;
                if (as == 0) score += 70;
                else if (as > 0) score += 40;
                if (cs == 0) score += 35;
                else if (cs > 0) score += 18;
            }
            if (!ok) continue;
            if (name.equals(kw)) score += 120;
            if (name.startsWith(kw)) score += 40;
            // 目录本身按热度降序，索引稍作平滑，让热门曲目稳定靠前
            score -= Math.min(25, i / 20000);
            hits.add(new Hit(i, score));
        }
        Collections.sort(hits, (a, b) -> {
            if (b.score != a.score) return Integer.compare(b.score, a.score);
            return Integer.compare(a.idx, b.idx);
        });
        JSONArray out = new JSONArray();
        int n = Math.min(max, hits.size());
        for (int i = 0; i < n; i++) out.put(item(hits.get(i).idx));
        return out;
    }

    // ------------------------------------------------------------ 视频地址解析

    private static String randomHex(int n) {
        String hex = "0123456789abcdef";
        Random r = new Random();
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(hex.charAt(r.nextInt(16)));
        return sb.toString();
    }

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static synchronized void ensureDevice() {
        if (deviceMac != null && !deviceMac.isEmpty() && deviceSn != null && !deviceSn.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(DataPaths.read(CFG_FILE) == null ? "{}" : DataPaths.read(CFG_FILE));
            deviceMac = o.optString("deviceMac", "");
            deviceSn = o.optString("deviceSn", "");
        } catch (Exception ignored) {}
        if (deviceMac.isEmpty() || deviceMac.length() != 12) {
            deviceMac = localMac();
            if (deviceMac.length() != 12) deviceMac = randomHex(12);
        }
        if (deviceSn.isEmpty() || deviceSn.length() < 8) deviceSn = randomHex(16);
        try {
            JSONObject o;
            try {
                o = new JSONObject(DataPaths.read(CFG_FILE) == null ? "{}" : DataPaths.read(CFG_FILE));
            } catch (Exception e) {
                o = new JSONObject();
            }
            o.put("deviceMac", deviceMac);
            o.put("deviceSn", deviceSn);
            if (!o.has("enabled")) o.put("enabled", false);
            DataPaths.write(CFG_FILE, o.toString());
        } catch (Exception ignored) {}
    }

    /** 读取本机非回环网卡 MAC，取不到返回空串；用于保持稳定的设备身份。 */
    private static String localMac() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> en = java.net.NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                java.net.NetworkInterface nif = en.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("wg") || name.startsWith("docker")) continue;
                byte[] hw = nif.getHardwareAddress();
                if (hw == null || hw.length != 6) continue;
                StringBuilder sb = new StringBuilder();
                for (byte b : hw) sb.append(String.format("%02x", b & 0xff));
                if (sb.length() == 12) return sb.toString();
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static String[] http(String method, String url, String body, String contentType) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(6000);
            c.setReadTimeout(12000);
            c.setRequestMethod(method);
            c.setRequestProperty("Accept", "*/*");
            // 点歌机源的风控只放行“干净”的请求：默认 Java/Dalvik UA、gzip 与 keep-alive 会被判异常。
            c.setRequestProperty("User-Agent", "Go-http-client/1.1");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Connection", "close");
            if ("POST".equals(method)) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", contentType == null ? "application/json" : contentType);
                c.getOutputStream().write((body == null ? "" : body).getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
            }
            String text = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            String cookie = c.getHeaderField("Set-Cookie");
            return new String[]{String.valueOf(code), text, cookie == null ? "" : cookie};
        } finally {
            c.disconnect();
        }
    }

    private static String tokenFor(String host) {
        long now = System.currentTimeMillis();
        String[] cached = TOKEN_CACHE.get(host);
        if (cached != null && now - Long.parseLong(cached[1]) < TOKEN_TTL_MS) return cached[0];
        ensureDevice();
        try {
            String ts = String.valueOf(now / 1000L);
            String params = "appid=" + APP_ID + "&mac=" + deviceMac + "_" + deviceSn
                    + "&sn=" + deviceSn + "&time=" + ts + "&ver=" + VER + "&vn=" + VN;
            String url = host + "/i.php?" + params + "&sign=" + md5(params + APP_KEY);
            String[] r = http("GET", url, null, null);
            if (!"200".equals(r[0])) {
                MusicLog.warn("muse", "token host=" + host + " http=" + r[0]);
                return "";
            }
            String body = r[1];
            JSONObject o = new JSONObject(body.substring(Math.max(0, body.indexOf('{'))));
            if (o.optInt("code", 0) != 200) {
                MusicLog.warn("muse", "token host=" + host + " body=" + body.substring(0, Math.min(120, body.length())));
                return "";
            }
            String token = o.optString("token", "");
            if (token.isEmpty()) return "";
            TOKEN_CACHE.put(host, new String[]{token, String.valueOf(now)});
            return token;
        } catch (Exception e) {
            return "";
        }
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return "";
        }
    }

    /** 按 musicno(tid) 换取真实 .ts 视频地址；支持 720/1080 画质偏好。 */
    public static JSONObject resolve(String remoteId, String resolution) throws Exception {
        String tid = remoteId == null ? "" : remoteId.trim();
        if (tid.isEmpty()) return MusicLibrary.err("bad_request", "缺少点歌编号");
        String res = resolution == null ? "1080" : resolution.trim();
        if (res.contains("720")) res = "720";
        else if (res.contains("480")) res = "480";
        else res = "1080";
        ensureDevice();
        String lastErr = "所有点歌机线路均不可用";
        for (String host : HOSTS) {
            String token = tokenFor(host);
            if (token.isEmpty()) { lastErr = host + " 取 token 失败"; continue; }
            try {
                String ts = String.valueOf(System.currentTimeMillis() / 1000L);
                String params = "appid=" + APP_ID
                        + "&device=" + deviceMac + "_" + deviceSn
                        + "&ish265=0&ls=1&musicno=" + tid
                        + "&resolution=" + res + "&sn=" + deviceSn
                        + "&time=" + ts + "&token=" + token;
                String url = host + "/music/do.php?" + params + "&sign=" + md5(params + SDK_KEY);
                String[] r = http("GET", url, null, null);
                String body = r[1] == null ? "" : r[1];
                if (!"200".equals(r[0])) { lastErr = host + " HTTP " + r[0]; continue; }
                JSONObject o = new JSONObject(body.substring(Math.max(0, body.indexOf('{'))));
                String data = o.optString("data", "");
                if (o.optInt("code", 0) == 200 && (data.startsWith("http://") || data.startsWith("https://"))) {
                    // zk 等源在风控/失效时返回 /music/poison/ 占位地址，不能当成可播流
                    if (data.contains("/music/poison/") || data.contains("/demo")) {
                        lastErr = host + " 返回占位地址";
                        MusicLog.warn("muse", "host=" + host + " tid=" + tid + " poison url");
                        continue;
                    }
                    MusicLog.count("muse.resolve", true);
                    MusicLog.info("muse", "resolve ok host=" + host + " tid=" + tid + " res=" + res
                            + " urlHost=" + hostOf(data));
                    return MusicLibrary.ok("url", data)
                            .put("platform", "muse")
                            .put("format", "ts")
                            .put("mime", "video/mp2t")
                            .put("resolution", res)
                            .put("lyric", "");
                }
                String codeStr = String.valueOf(o.optInt("code", 0));
                String msg = o.optString("msg", "");
                if (msg.contains("异常行为") || o.optInt("code", 0) == 403) {
                    lastErr = host + " 风控拦截（403，按出口 IP 试用窗口计，可稍后重试或切换 B 站源）";
                    MusicLog.warn("muse", "do.php risk-blocked host=" + host + " msg=" + msg);
                    continue;
                }
                lastErr = host + " code=" + codeStr + " msg=" + msg;
                MusicLog.warn("muse", "do.php host=" + host + " tid=" + tid + " res=" + res + " body=" + body.substring(0, Math.min(180, body.length())));
            } catch (Exception e) {
                lastErr = host + " " + e.getMessage();
            }
        }
        MusicLog.count("muse.resolve", false);
        return MusicLibrary.err("muse_failed", "点歌机视频解析失败：" + lastErr);
    }
}

