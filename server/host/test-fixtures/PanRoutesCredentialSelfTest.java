package routes;

import core.PanAccounts;
import org.json.JSONObject;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 凭据规范化 + 账号中心 apply 自测：OpenList token / refresh_token 导入后的字段保留。
 * 运行（server/host 下，先 build.bat）：
 * javac -encoding UTF-8 -cp "classes;libs/*" -d test-fixtures/classes test-fixtures/PanRoutesCredentialSelfTest.java
 * java -cp "classes;test-fixtures/classes;libs/*" routes.PanRoutesCredentialSelfTest
 */
public final class PanRoutesCredentialSelfTest {

    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("meow-pan-cred-selftest");
        System.setProperty("meow.data", dir.toString());

        store("xunlei", "{\"access_token\":\"xl-at\",\"refresh_token\":\"xl-rt\",\"captchaToken\":\"xl-cap\",\"deviceid\":\"0123456789abcdef0123456789abcdef\"}", true);
        JSONObject xlLib = new JSONObject().put("id", "self-thunder").put("provider", "thunder");
        JSONObject xl = PanAccounts.apply(xlLib);
        check("xunlei refresh-only kept", "xl-rt".equals(xl.optString("refreshToken")));
        check("xunlei captchaToken kept", "xl-cap".equals(xl.optString("captchaToken")));
        check("xunlei deviceId kept", xl.optString("deviceId").length() == 32);
        check("xunlei canRefresh", PanAccounts.canRefresh("xunlei", PanAccounts.rawCredential("thunder")));

        store("ali", "{\"access_token\":\"ali-at\",\"refresh_token\":\"ali-rt\",\"client_id\":\"cid\",\"client_secret\":\"sec\"}", true);
        JSONObject ali = PanAccounts.apply(new JSONObject().put("id", "self-ali").put("provider", "aliyun"));
        check("ali access kept", "ali-at".equals(ali.optString("accessToken")));
        check("ali refresh-only kept", "ali-rt".equals(ali.optString("refreshToken")));
        check("ali client creds kept", "cid".equals(ali.optString("clientId")) && "sec".equals(ali.optString("clientSecret")));

        store("cloud123", "{\"access_token\":\"123-at\",\"refresh_token\":\"123-rt\",\"clientId\":\"123-cid\",\"clientSecret\":\"123-sec\"}", true);
        JSONObject p123 = PanAccounts.apply(new JSONObject().put("id", "self-123").put("provider", "pan123"));
        check("123 token kept", "123-at".equals(p123.optString("accessToken")));
        check("123 refresh kept", "123-rt".equals(p123.optString("refreshToken")));
        check("123 client creds kept", "123-cid".equals(p123.optString("clientId"))
                && "123-sec".equals(p123.optString("clientSecret")));
        check("123 canRefresh", PanAccounts.canRefresh("cloud123", PanAccounts.rawCredential("pan123")));

        store("guangya", "{\"token_resp\":{\"access_token\":\"gy-at\",\"refresh_token\":\"gy-rt\"},\"deviceid\":\"abcdef0123456789abcdef0123456789\",\"client_id\":\"gy-cid\",\"captchaToken\":\"gy-cap\"}", true);
        JSONObject gy = PanAccounts.apply(new JSONObject().put("id", "self-gy").put("provider", "guangya"));
        check("guangya token kept", "gy-at".equals(gy.optString("accessToken")));
        check("guangya client_id kept", "gy-cid".equals(gy.optString("clientId")));
        check("guangya captcha kept", "gy-cap".equals(gy.optString("captchaToken")));
        check("guangya canRefresh", PanAccounts.canRefresh("guangya", PanAccounts.rawCredential("guangya")));

        store("cloud189", "COOKIE_LOGIN_USER=ok; OTHER=1", true);
        JSONObject ty = PanAccounts.apply(new JSONObject().put("id", "self-ty").put("provider", "tianyi"));
        check("189 cookie kept", ty.optString("cookie").contains("COOKIE_LOGIN_USER=ok"));

        store("mobile139", "{\"Authorization\":\"cGM6YWNjdDp0b2s=\"}", true);
        JSONObject m139 = PanAccounts.apply(new JSONObject().put("id", "self-139").put("provider", "mobile139"));
        check("139 authorization kept", "cGM6YWNjdDp0b2s=".equals(m139.optString("accessToken")));

        store("xunlei", "{\"foo\":\"bar\"}", false);

        if (failed > 0) {
            System.err.println("PanRoutesCredentialSelfTest FAILED: " + failed);
            System.exit(1);
        }
        System.out.println("PanRoutesCredentialSelfTest OK");
    }

    private static void store(String site, String raw, boolean expectOk) throws Exception {
        JSONObject r = PanRoutes.storeCredential(site, raw);
        check(site + " store ok=" + expectOk, r.optBoolean("ok", false) == expectOk);
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            failed++;
            System.err.println("FAIL: " + name);
        } else {
            System.out.println("PASS: " + name);
        }
    }
}