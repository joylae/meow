package core;

import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

public final class OpenListFile {
    public final String url;
    public final long size;
    public final boolean direct;

    private OpenListFile(String url, long size, boolean direct) {
        this.url = url;
        this.size = size;
        this.direct = direct;
    }

    public static OpenListFile resolve(String baseUrl, String full, JSONObject data)
            throws UnsupportedEncodingException {
        // OpenList 按包含账号根目录的完整路径签名，片库相对路径无法还原它。
        okhttp3.HttpUrl base = okhttp3.HttpUrl.get(baseUrl + "/");
        okhttp3.HttpUrl raw = base.resolve(data.optString("raw_url", ""));
        if (raw != null && raw.scheme().equals(base.scheme())
                && raw.host().equals(base.host()) && raw.port() == base.port()
                && raw.username().isEmpty() && raw.password().isEmpty()
                && (raw.encodedPath().startsWith(base.encodedPath() + "p/")
                    || raw.encodedPath().startsWith(base.encodedPath() + "d/"))) {
            String signature = raw.queryParameter("sign");
            boolean direct = raw.isHttps() && signature != null && !signature.trim().isEmpty();
            return new OpenListFile(raw.toString(), data.optLong("size", -1), direct);
        }

        String sign = data.optString("sign", "");
        String url = Library.joinUrl(baseUrl + "/d/", full);
        if (!sign.isEmpty()) {
            url += (url.contains("?") ? "&" : "?") + "sign=" + URLEncoder.encode(sign, "UTF-8");
        }
        return new OpenListFile(url, data.optLong("size", -1), false);
    }
}
