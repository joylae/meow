package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * GitHub 加速的共享后端工具：与设置页「网络与加速 → GitHub 加速」和配置导入
 * 使用同一套公开 GitHub host 判定、代理前缀拼接与请求体 proxies 解析规则。
 */
public final class GitAccel {

    private GitAccel() {
    }

    /** 请求体里的 proxies 数组（只接受 https、最多 8 个）。 */
    public static List<String> proxiesFromJson(JSONObject in) {
        JSONArray arr = in == null ? null : in.optJSONArray("proxies");
        if (arr == null) return new ArrayList<>();
        List<String> raw = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) raw.add(arr.optString(i, ""));
        return normalizeProxies(raw);
    }

    /** 清洗代理前缀：只接受 https、无空格、最多 8 个并去重。 */
    public static List<String> normalizeProxies(List<String> in) {
        List<String> out = new ArrayList<>();
        if (in == null) return out;
        for (String raw : in) {
            if (raw == null) continue;
            String s = raw.trim();
            if (!s.startsWith("https://") || s.indexOf(' ') >= 0 || s.length() > 512) continue;
            if (!out.contains(s) && out.size() < 8) out.add(s);
        }
        return out;
    }

    /** 只有公开 GitHub 文件地址才挂代理；api.github.com（token 路径）不挂。 */
    public static boolean isPublicGithubHost(String url) {
        try {
            String host = new URL(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase();
            if ("raw.githubusercontent.com".equals(host)
                    || "gist.githubusercontent.com".equals(host)) return true;
            if ("github.com".equals(host)) {
                return url.contains("/releases/download/") || url.contains("/releases/latest/download/");
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    public static String applyProxyPrefix(String prefix, String url) {
        String p = prefix == null ? "" : prefix.trim();
        if (!p.startsWith("https://") || p.indexOf(' ') >= 0) return null;
        if (p.contains("{url}")) return p.replace("{url}", url);
        return p.endsWith("/") ? p + url : p + "/" + url;
    }
}
