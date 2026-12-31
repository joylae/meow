import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONObject;

import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 弹幕候选统一评分 / 缓存上下文 / 聚合参数透传自测。
 *
 * <p>运行（在 server/host 下，先编译宿主与测试）：
 * <pre>
 * javac -encoding UTF-8 -cp "classes;libs/*" -d .tmp/selftest-classes test-fixtures/DanmakuRankSelfTest.java
 * java -cp "classes;.tmp/selftest-classes;libs/*" DanmakuRankSelfTest
 * </pre>
 */
public final class DanmakuRankSelfTest {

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

    private static Object newPick(Class<?> pickCls, String source, int score) throws Exception {
        Constructor<?> ctor = pickCls.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object p = ctor.newInstance();
        Field fSource = pickCls.getDeclaredField("source");
        fSource.setAccessible(true);
        fSource.set(p, source);
        Field fScore = pickCls.getDeclaredField("score");
        fScore.setAccessible(true);
        fScore.setInt(p, score);
        return p;
    }

    public static void main(String[] args) throws Exception {
        Class<?> rank = Class.forName("core.DanmakuRank");

        // 1) 年份/剧集标题归一
        String series = (String) rank.getMethod("seriesTitleOf", String.class)
                .invoke(null, "新聊斋(2026)【电视剧】from tencent - 【qq】 08:素秋(二)");
        check("Fongmi 候选名归一到剧名+年份（实际 " + series + "）",
                "新聊斋(2026)".equals(series));
        int year = (Integer) rank.getMethod("parseYearOf", String.class)
                .invoke(null, "新聊斋(2026) 第8集");
        check("年份解析为 2026（实际 " + year + "）", year == 2026);
        check("同年 rank=0", (Integer) rank.getMethod("yearRank", int.class, int.class)
                .invoke(null, 2026, 2026) == 0);
        check("未知年份 rank=1", (Integer) rank.getMethod("yearRank", int.class, int.class)
                .invoke(null, 0, 2026) == 1);
        check("错年 rank=2", (Integer) rank.getMethod("yearRank", int.class, int.class)
                .invoke(null, 2005, 2026) == 2);

        // 2) 统一评分：正片 > 别名 / 衍生 / 错年
        Method score = rank.getMethod("scoreSeries", String.class, String.class, int.class,
                int.class, int.class, int.class, String.class);
        int exact = (Integer) score.invoke(null, "新聊斋", "新聊斋(2026)", 2026, 30, 8, 2026, "电视剧");
        int alias = (Integer) score.invoke(null, "新聊斋", "新聊斋婴宁狐笑倾心", 0, 30, 8, 2026, "电视剧");
        int wrongYear = (Integer) score.invoke(null, "新聊斋", "新聊斋志异(2005)", 2005, 30, 8, 2026, "电视剧");
        int spinoff = (Integer) score.invoke(null, "新聊斋", "新聊斋 解说", 2026, 30, 8, 2026, "电视剧");
        check("同年正片分数最高（实际 " + exact + "）", exact > alias);
        check("2026 正片压过 2005 错年（" + exact + " vs " + wrongYear + "）", exact > wrongYear);
        check("正片压过同名解说（" + exact + " vs " + spinoff + "）", exact > spinoff);
        int tinyCount = (Integer) score.invoke(null, "新聊斋", "新聊斋(2026)", 2026, 30, 8, 2026, "电视剧");
        int notEnough = (Integer) score.invoke(null, "新聊斋", "新聊斋(2026)", 2026, 3, 8, 2026, "电视剧");
        check("集数覆盖不足被降权（" + tinyCount + " vs " + notEnough + "）", tinyCount > notEnough);

        Method deriv = rank.getMethod("isDerivativeCandidate", String.class, String.class, String.class);
        check("衍生剧《新聊斋之xxx》标为衍生",
                (Boolean) deriv.invoke(null, "新聊斋", "新聊斋之xxx", "新聊斋之xxx"));
        check("正片《新聊斋(2026)》不标衍生",
                !(Boolean) deriv.invoke(null, "新聊斋", "新聊斋(2026)", "新聊斋(2026)"));
        check("解说标为衍生",
                (Boolean) deriv.invoke(null, "新聊斋", "新聊斋 解说", "新聊斋 解说"));

        // 3) 跨源竞争：匹配分优先，条数只做同分参考
        Class<?> api = Class.forName("ApiServer");
        Class<?> pickCls = Class.forName("ApiServer$DmPick");
        Method better = api.getDeclaredMethod("dmResultBetter", pickCls, int.class, pickCls, int.class);
        better.setAccessible(true);
        Object exactPick = newPick(pickCls, "iqiyi", 260);
        Object wrongPick = newPick(pickCls, "aggregator", 50);
        check("匹配分高的小源压过条数多的错候选",
                (Boolean) better.invoke(null, exactPick, 16, wrongPick, 50_000));
        check("错候选条数再多也不能反过来压过匹配分",
                !(Boolean) better.invoke(null, wrongPick, 50_000, exactPick, 16));
        Object aggPick = newPick(pickCls, "aggregator", 220);
        Object singlePick = newPick(pickCls, "tencent", 220);
        check("同分时聚合合并结果 ≥0.5 倍即可优先",
                (Boolean) better.invoke(null, aggPick, 400, singlePick, 700));
        check("同分时单源不足聚合 2 倍不反超",
                !(Boolean) better.invoke(null, singlePick, 500, aggPick, 400));

        // 4) 缓存键带年份 / 分段 / prefer / 配置指纹
        Method dmKey = api.getDeclaredMethod("dmCacheKey", String.class, int.class, int.class,
                String.class, String.class);
        dmKey.setAccessible(true);
        String k2026 = (String) dmKey.invoke(null, "新聊斋", 8, 2026, "", "");
        String k2005 = (String) dmKey.invoke(null, "新聊斋", 8, 2005, "", "");
        String kPart = (String) dmKey.invoke(null, "新聊斋", 8, 2026, "下", "");
        String kPrefer = (String) dmKey.invoke(null, "新聊斋", 8, 2026, "", "tencent");
        check("2026/2005 缓存键不同", !k2026.equals(k2005));
        check("上/下分段（空 vs 下）缓存键不同", !k2026.equals(kPart));
        check("prefer 进缓存键", !k2026.equals(kPrefer));
        check("缓存键含年份与配置指纹", k2026.contains("|y2026") && k2026.contains("|cfg"));

        // 5) 手动搜索聚合透传 year/episode/part（3 参兼容签名仍在）
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> captured = new AtomicReference<>("");
        server.createContext("/api/v2/fongmi/danmaku", (HttpExchange ex) -> {
            captured.set(ex.getRequestURI().getRawQuery());
            String body = "[{\"name\":\"新聊斋(2026)【电视剧】from tencent - 【qq】 08:素秋(二)\",\"url\":\"http://x/8\"}]";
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
                    new Class<?>[]{String.class, String.class, int.class, int.class, int.class, String.class},
                    host, "新聊斋", 3000, 2026, 8, "下");
            String q = captured.get() == null ? "" : captured.get();
            check("6 参 searchAggregator 透传 year=2026（实际 " + q + "）", q.contains("year=2026"));
            check("6 参 searchAggregator 透传 episode=8", q.contains("episode=8"));
            check("6 参 searchAggregator 透传 part=下", q.contains("part=%E4%B8%8B"));
            check("6 参 searchAggregator 返回候选", rows.size() == 1);

            captured.set("");
            @SuppressWarnings("unchecked")
            List<JSONObject> rows3 = (List<JSONObject>) invokePrivate(api, "searchAggregator",
                    new Class<?>[]{String.class, String.class, int.class}, host, "新聊斋", 3000);
            check("3 参兼容签名仍可用且返回候选", rows3.size() == 1);
        } finally {
            server.stop(0);
        }

        if (failed > 0) {
            System.err.println("DanmakuRankSelfTest FAILED: " + failed);
            System.exit(1);
        }
        System.out.println("DanmakuRankSelfTest OK");
    }
}
