import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONObject;

import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 手动搜索弹幕回归自测（2026-12-30《新聊斋》）。
 *
 * <p>覆盖四类回归：
 * 1) Fongmi 候选名 `... - 【qq】 08:素秋(二)` 必须解析出第 8 集，不能全落 9999；
 * 2) 未知集号 9999 的候选不能被同平台去重折叠成 1 条；
 * 3) 现代腾讯专辑 cid（mzc00200...）不能被误判成 vid；
 * 4) searchAggregator 返回的候选带有正确 episode/year，供前端按年份排序。
 *
 * <p>仓库没有 JUnit，用 main + 退出码（与 DanmakuTemplateSelfTest 同风格）。
 * 运行（在 server/host 下，先编译宿主与测试）：
 * <pre>
 * javac -encoding UTF-8 -cp "classes;libs/*" -d .tmp/selftest-classes test-fixtures/DanmakuSearchFallbackSelfTest.java
 * java -cp "classes;.tmp/selftest-classes;libs/*" DanmakuSearchFallbackSelfTest
 * </pre>
 */
public final class DanmakuSearchFallbackSelfTest {

    private static int failed = 0;

    private static void check(String label, boolean ok) {
        if (!ok) failed++;
        System.out.println((ok ? "PASS " : "FAIL ") + label);
    }

    private static Object invokePrivate(Class<?> api, String name, Class<?>[] types, Object... args)
            throws Exception {
        Method m = api.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    public static void main(String[] args) throws Exception {
        Class<?> api = Class.forName("ApiServer");

        // 1) 新聊斋 Fongmi 候选名的分集解析
        String ep8Name = "新聊斋(2026)【电视剧】from tencent - 【qq】 08:素秋(二) 纸人黑化？要长生，要打造纸人世界";
        String ep1Name = "新聊斋(2026)【电视剧】from tencent - 【qq】 01:美人首(一) 志怪经典再现！一恐未平一恐又起";
        int ep8 = (Integer) invokePrivate(api, "parseEpisodeFromName",
                new Class<?>[]{String.class}, ep8Name);
        int ep1 = (Integer) invokePrivate(api, "parseEpisodeFromName",
                new Class<?>[]{String.class}, ep1Name);
        check("Fongmi `08:素秋` 解析为第 8 集（实际 " + ep8 + "）", ep8 == 8);
        check("Fongmi `01:美人首` 解析为第 1 集（实际 " + ep1 + "）", ep1 == 1);
        int classic = (Integer) invokePrivate(api, "parseEpisodeFromName",
                new Class<?>[]{String.class}, "剧名 - 第7集：终章");
        check("原有 第N集 解析不回退（实际 " + classic + "）", classic == 7);
        int explicit = (Integer) invokePrivate(api, "parseEpisodeFromName",
                new Class<?>[]{String.class}, "剧名 - EP12 特别篇");
        check("原有 EPnn 解析不回退（实际 " + explicit + "）", explicit == 12);
        int extra = (Integer) invokePrivate(api, "parseEpisodeFromName",
                new Class<?>[]{String.class}, "新聊斋(2026)【电视剧】from tencent - 【qq】 彩蛋1");
        check("彩蛋未知集号仍为 9999（实际 " + extra + "）", extra == 9999);

        // 2) 未知集号不按平台折叠；已知集号重复仍去重
        List<JSONObject> cands = new ArrayList<>();
        cands.add(new JSONObject().put("name", "彩蛋1").put("url", "http://x/1")
                .put("source", "tencent").put("episode", 9999).put("part", "").put("via", "aggregator"));
        cands.add(new JSONObject().put("name", "彩蛋2").put("url", "http://x/2")
                .put("source", "tencent").put("episode", 9999).put("part", "").put("via", "aggregator"));
        cands.add(new JSONObject().put("name", "01:美人首").put("url", "http://x/3")
                .put("source", "tencent").put("episode", 1).put("part", "").put("via", "aggregator"));
        cands.add(new JSONObject().put("name", "01:美人首 direct").put("url", "http://x/4")
                .put("source", "tencent").put("episode", 1).put("part", "").put("via", "direct"));
        @SuppressWarnings("unchecked")
        List<JSONObject> deduped = (List<JSONObject>) invokePrivate(api, "dedupeDanmakuCandidates",
                new Class<?>[]{List.class}, cands);
        check("未知集号 2 条全部保留（实际 " + deduped.size() + " 条总计）", deduped.size() == 3);
        boolean keptBothExtras = false;
        boolean keptDirectEp1 = false;
        int extras = 0;
        for (JSONObject o : deduped) {
            if (o.optInt("episode") == 9999) extras++;
            if (o.optInt("episode") == 1 && "direct".equals(o.optString("via"))) keptDirectEp1 = true;
        }
        keptBothExtras = extras == 2;
        check("未知集号两条都在", keptBothExtras);
        check("已知第1集仍优先留 direct 去重", keptDirectEp1);

        // 2b) 同平台同集号但年份不同（2026 vs 2005）不是同一条，不能互相替换
        List<JSONObject> yearCands = new ArrayList<>();
        yearCands.add(new JSONObject().put("name", "新聊斋(2026) 第1集").put("url", "http://x/2026")
                .put("source", "tencent").put("episode", 1).put("part", "").put("year", 2026)
                .put("via", "aggregator"));
        yearCands.add(new JSONObject().put("name", "新聊斋志异(2005) 第1集").put("url", "http://x/2005")
                .put("source", "tencent").put("episode", 1).put("part", "").put("year", 2005)
                .put("via", "direct"));
        @SuppressWarnings("unchecked")
        List<JSONObject> yearDeduped = (List<JSONObject>) invokePrivate(api, "dedupeDanmakuCandidates",
                new Class<?>[]{List.class}, yearCands);
        check("同平台同集不同年份都保留（实际 " + yearDeduped.size() + " 条）", yearDeduped.size() == 2);
        check("2026 候选保持排序在前",
                yearDeduped.size() == 2 && yearDeduped.get(0).optInt("year") == 2026);

        // 3) 腾讯 cid / vid 判据
        boolean cid = (Boolean) invokePrivate(api, "looksLikeTencentVid",
                new Class<?>[]{String.class}, "mzc002008mqkh7a");
        boolean vid = (Boolean) invokePrivate(api, "looksLikeTencentVid",
                new Class<?>[]{String.class}, "l4103tnmcwz");
        boolean numericCid = (Boolean) invokePrivate(api, "looksLikeTencentVid",
                new Class<?>[]{String.class}, "1234567890123");
        check("mzc002008mqkh7a 判为 cid", !cid);
        check("l4103tnmcwz 判为 vid", vid);
        check("纯数字判为 cid", !numericCid);

        // 4) searchAggregator 解析真实样本
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/fongmi/danmaku", (HttpExchange ex) -> {
            String body = "[{\"name\":\"新聊斋(2026)【电视剧】from tencent - 【qq】 01:美人首(一)\",\"url\":\"http://x/1\"},"
                    + "{\"name\":\"新聊斋(2026)【电视剧】from tencent - 【qq】 08:素秋(二)\",\"url\":\"http://x/8\"},"
                    + "{\"name\":\"新聊斋(2026)【电视剧】from tencent - 【qq】 彩蛋1\",\"url\":\"http://x/e\"}]";
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
            ex.close();
        });
        server.start();
        try {
            String host = "http://127.0.0.1:" + server.getAddress().getPort();
            @SuppressWarnings("unchecked")
            List<JSONObject> rows = (List<JSONObject>) invokePrivate(api, "searchAggregator",
                    new Class<?>[]{String.class, String.class, int.class}, host, "新聊斋", 3000);
            check("searchAggregator 保留全部 3 条（实际 " + rows.size() + "）", rows.size() == 3);
            boolean gotEp1 = false, gotEp8 = false, gotUnknown = false, yearsOk = true;
            for (JSONObject o : rows) {
                int ep = o.optInt("episode", -1);
                if (ep == 1) gotEp1 = true;
                if (ep == 8) gotEp8 = true;
                if (ep == 9999) gotUnknown = true;
                if (o.optInt("year", 0) != 2026) yearsOk = false;
            }
            check("候选解析出第 1 集", gotEp1);
            check("候选解析出第 8 集", gotEp8);
            check("彩蛋候选保留为未知集号", gotUnknown);
            check("候选带年份 2026", yearsOk);
        } finally {
            server.stop(0);
        }

        if (failed > 0) {
            System.err.println("DanmakuSearchFallbackSelfTest FAILED: " + failed);
            System.exit(1);
        }
        System.out.println("DanmakuSearchFallbackSelfTest OK");
    }
}
