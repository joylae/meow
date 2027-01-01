import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class DoubanSelfTest {
    private static String base;
    private static final List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();

    private static JSONObject request(String path, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (var out = c.getOutputStream()) { out.write(body.toString().getBytes(UTF_8)); }
        }
        try (var in = c.getResponseCode() == 405 ? c.getErrorStream() : c.getInputStream()) {
            return new JSONObject(new String(in.readAllBytes(), UTF_8));
        } finally {
            c.disconnect();
        }
    }

    private static JSONObject category(String id, int page, JSONObject filters) throws Exception {
        return request("/api/Douban/category", new JSONObject().put("id", id)
                .put("page", String.valueOf(page)).put("filters", filters));
    }

    private static String upstream(String path) {
        if (path.startsWith("/api/v2/search/anime") && path.contains("旅途")) {
            return "{animes:[{animeId:4,animeTitle:'旅途(2024)【综艺】from 360'},"
                    + "{animeId:5,animeTitle:'旅途(2024)【综艺】from tencent'}]}";
        }
        if (path.endsWith("bangumi/4")) return "{bangumi:{episodes:[{episodeTitle:'第1期上：首发'},{episodeTitle:'先导片：引子'}]}}";
        if (path.endsWith("bangumi/5")) return "{bangumi:{episodes:[{episodeTitle:'先导片：引子'},{episodeTitle:'第1期上：首发'}]}}";
        if (path.startsWith("/api/v2/search/anime")) {
            return "{animes:[{animeId:1,animeTitle:'庆余年 第二季(2024)【电视剧】from 360'},"
                    + "{animeId:2,animeTitle:'庆余年 第二季(2024)【电视剧】from tencent'},"
                    + "{animeId:3,animeTitle:'庆余年 第二季(2021)【电视剧】from wrong'}]}";
        }
        if (path.endsWith("bangumi/1")) return "{bangumi:{episodes:[{episodeTitle:'第1集'}]}}";
        if (path.endsWith("bangumi/2")) {
            return "{bangumi:{episodes:[{episodeTitle:'【qq】 庆余年第二季 第1集 范闲死讯传遍全城'},"
                    + "{episodeTitle:'【qq】 EP02：闯宫'},{episodeTitle:'【qq】 特别加更：幕后'},"
                    + "{episodeTitle:'【qq】 第1期上纯享·单人剪辑'},{episodeTitle:'【qq】 第1期超前彩蛋：幕后'}]}}";
        }
        if (path.startsWith("/j/subject_suggest")) {
            return "[{title:'无关电影',year:'2024',id:'5000'},"
                    + "{title:'测试剧',year:'2001',id:'6000'},{title:'测试剧',year:'2024',id:'8888'}]";
        }
        if (path.contains("/interests?")) {
            return "{total:26,interests:[{id:'55',user:{name:'阿青',avatar:'https://test/avatar'},"
                    + "rating:{value:4},vote_count:18,create_time:'2026-01-01',comment:'看完了'}]}";
        }
        if (path.contains("tags=电视剧,2026") && path.contains("playable=1")) {
            return "{total:3,items:[{id:'6502',title:'当年作品',year:'2026',pic:{normal:'s'}},"
                    + "{id:'6503',title:'补充作品',year:'2026',pic:{normal:'s'}},"
                    + "{id:'6501',title:'短剧',year:'2026',pic:{normal:'s'}}]}";
        }
        if (path.contains("tags=短剧,2026") || path.contains("tags=电视剧,2026")) {
            String id = path.contains("tags=短剧") ? "6501" : "6502";
            return "{total:2,items:[{id:'6500',title:'待播',year:'2030',pic:{normal:'s'}},"
                    + "{id:'" + id + "',title:'当年作品',card_subtitle:'2026 / 韩国 / 剧情',pic:{normal:'s'}}]}";
        }
        if (path.contains("tags=短剧,古装")) {
            if (path.contains("&start=0&")) return "{total:2,items:[{id:'6100'}]}";
            return "{total:2,items:[{id:'6101'}]}";
        }
        if (path.contains("tags=电视剧,家庭")) {
            int year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
            String mainland = "card_subtitle:'" + year + " / 中国大陆 / 家庭',";
            String recent = mainland + "year:'" + year + "',";
            return "{total:6,items:["
                    + "{" + recent + "id:'1',title:'无评分无平台',vendor_count:0,rating:{value:0},pic:{normal:'x'}},"
                    + "{" + mainland + "id:'2',title:'有评分',vendor_count:0,rating:{value:8.1},pic:{normal:'x'}},"
                    + "{" + recent + "id:'3',title:'有平台',vendor_count:1,pic:{normal:'x'}},"
                    + "{year:'" + (year-2) + "',card_subtitle:'中国大陆 / 家庭',id:'4',title:'老剧',vendor_count:0,pic:{normal:'x'}},"
                    + "{year:'" + year + "',card_subtitle:'日本 / 家庭',id:'5',title:'日剧',vendor_count:0,pic:{normal:'x'}},"
                    + "{card_subtitle:'" + (year-1) + " / 中国大陆 / 家庭',id:'6',title:'去年无平台',vendor_count:0,pic:{normal:'x'}}]}";
        }
        if (path.contains("tags=电视剧,古装")) {
            if (path.contains("&start=0&")) return "{total:5,items:[{id:'6100',title:'短剧',pic:{normal:'s'}},"
                    + "{id:'6101',title:'短剧二',pic:{normal:'s'}}]}";
            return "{total:5,items:[{id:'6200',title:'长剧',pic:{normal:'s'}},"
                    + "{id:'6200',title:'长剧',pic:{normal:'s'}},{id:'6201',title:'长剧二',pic:{normal:'s'}}]}";
        }
        if (path.contains("tags=短剧")) {
            return "{total:1,items:[{id:'6100',title:'没有类型标记',pic:{normal:'s'}}]}";
        }
        if (path.contains("tags=电视剧")) {
            StringBuilder items = new StringBuilder();
            for (int i = 0; i < 22; i++) {
                items.append(",{id:'").append(7000 + i).append("',title:'剧集',pic:{normal:'x'}}");
            }
            return "{total:25,items:[{id:'6100',title:'没有类型标记',pic:{normal:'s'}},"
                    + "{id:'6101',title:'微剧',card_subtitle:'2026 / 中国大陆 / 爱情 短片',pic:{normal:'s'}},"
                    + "{id:'6102',title:'有标签',tags:[{name:'豆瓣评分最高大陆微短剧'}],pic:{normal:'s'}}"
                    + items + "]}";
        }
        return "{total:42,items:[{id:'8888',title:'剧名',pic:{normal:'https://test/1.jpg'}},"
                + "{id:'film_genre_31',type:'chart',title:'高分电影榜',pic:{normal:'x'}},{id:'9',title:'无海报'},{id:'8',title:'广告',type:'ad',pic:{normal:'x'}}]}";
    }

    private static void discovery() throws Exception {
        JSONObject home = request("/api/Douban/home", null);
        JSONArray tabs = home.getJSONArray("class");
        String[] names = {"电视剧", "电影", "综艺", "动漫", "短剧", "榜单"};
        assert tabs.length() == names.length : tabs;
        assert tabs.getJSONObject(4).getString("type_id").equals("short");
        for (int i = 0; i < names.length; i++) {
            assert tabs.getJSONObject(i).getString("type_name").equals(names[i]);
        }
        JSONArray ranks = home.getJSONObject("filters").getJSONArray("rank");
        assert ranks.length() == 1;
        JSONArray values = ranks.getJSONObject(0).getJSONArray("value");
        String[] ids = {"tv_real_time_hotest", "movie_real_time_hotest", "tv_chinese_best_weekly",
                "tv_global_best_weekly", "movie_weekly_best", "show_chinese_best_weekly",
                "show_global_best_weekly", "movie_top250", "movie_hot", "movie_showing", "tv_hot", "show_hot"};
        assert values.length() == ids.length;
        for (int i = 0; i < ids.length; i++) {
            JSONObject f = new JSONObject().put("list", values.getJSONObject(i).getString("v"));
            JSONObject result = category("rank", 2, f);
            assert result.getJSONArray("list").length() == 1 : result;
            assert result.getInt("pagecount") == 3;
            assert calls.get(calls.size()-1).contains("/subject_collection/" + ids[i] + "/items?start=20&count=20");
        }
        for (String id : List.of("tv_hot", "show_hot", "movie_hot", "hot_gaia", "movie_all")) {
            assert category(id, 1, new JSONObject()).getJSONArray("list").length() == 1;
        }
        int before = calls.size();
        category("rank", 1, new JSONObject().put("list", "../bad"));
        category("rank", 1, new JSONObject().put("list", "unknown_chart"));
        assert calls.size() == before;
    }

    private static void filters() throws Exception {
        JSONObject f = request("/api/Douban/home", null).getJSONObject("filters");
        for (String id : List.of("tv", "short", "anime", "movie", "show")) {
            JSONArray groups = f.getJSONArray(id);
            assert groups.length() == 4;
            assert groups.getJSONObject(3).getJSONArray("value").getJSONObject(0).getString("v").isEmpty();
        }
        JSONObject want = new JSONObject().put("genre", "悬疑").put("region", "韩国").put("year", "2025").put("sort", "S");
        JSONObject first = category("tv", 1, want);
        assert first.getInt("total") == 22 && first.getInt("pagecount") == 2 : first;
        assert first.getJSONArray("list").length() == 20;
        assert first.getJSONArray("list").getJSONObject(0).getString("vod_id").equals("7000");
        String tv = calls.get(calls.size()-1);
        assert tv.contains("/tv/recommend") && tv.contains("tags=电视剧,悬疑,韩国,2025") && tv.contains("sort=S") : tv;
        assert tv.contains("\"形式\":\"悬疑\"") && tv.contains("\"地区\":\"韩国\"");
        int n = calls.size();
        JSONObject second = category("tv_all", 2, want);
        assert second.getJSONArray("list").length() == 2;
        assert second.getJSONArray("list").getJSONObject(0).getString("vod_id").equals("7020");
        assert calls.size() == n;
        category("tv", 1, want.put("year", "2024"));
        assert calls.size() == n + 2;
        JSONObject costume = category("tv", 1, new JSONObject().put("genre", "古装"));
        assert costume.getInt("total") == 2 && costume.getInt("pagecount") == 1 : costume;
        assert costume.getJSONArray("list").getJSONObject(0).getString("vod_id").equals("6200");
        assert costume.getJSONArray("list").getJSONObject(1).getString("vod_id").equals("6201");
        JSONArray family = category("tv", 1, new JSONObject().put("genre", "家庭")).getJSONArray("list");
        assert family.length() == 4 : family;
        for (int i = 0; i < family.length(); i++) {
            assert family.getJSONObject(i).getString("vod_id").equals(String.valueOf(i + 2)) : family;
        }
        JSONObject shortPage = category("short", 1, new JSONObject());
        assert shortPage.getJSONArray("list").getJSONObject(0).getString("vod_id").equals("6100");
        String shorts = calls.get(calls.size()-1);
        assert shorts.contains("/tv/recommend?sort=U") && shorts.contains("tags=短剧&start=0") : shorts;
        category("short", 1, new JSONObject().put("genre", "爱情").put("region", "中国大陆")
                .put("year", "2026").put("sort", "S"));
        String filtered = calls.get(calls.size()-1);
        assert filtered.contains("/tv/recommend?sort=S") && filtered.contains("\"类型\":\"电视剧\"")
                && filtered.contains("\"形式\":\"短剧\"") && filtered.contains("\"地区\":\"中国大陆\"")
                && filtered.contains("tags=短剧,爱情,中国大陆,2026&start=0") : filtered;
        for (String channel : List.of("tv", "short")) {
            JSONObject exact = category(channel, 1, new JSONObject().put("year", "2026"));
            assert exact.getInt("total") == ("tv".equals(channel) ? 2 : 1) : exact;
            assert exact.getJSONArray("list").getJSONObject(0).getString("vod_year").equals("2026");
            if ("tv".equals(channel)) assert exact.getJSONArray("list").getJSONObject(1).getString("vod_id").equals("6503");
        }
        category("anime", 1, new JSONObject().put("genre", "奇幻").put("region", "日本"));
        String anime = calls.get(calls.size()-1);
        assert anime.contains("tags=动画,奇幻,日本") && anime.contains("sort=U") && anime.contains("\"形式\":\"动画\"");
        category("movie", 1, new JSONObject().put("genre", "动画"));
        assert calls.get(calls.size()-1).contains("/movie/recommend");
        category("show", 1, new JSONObject().put("genre", "真人秀"));
        assert calls.get(calls.size()-1).contains("tags=综艺,真人秀");
    }

    private static void comments() throws Exception {
        for (String path : List.of("/api/douban/comments", "/api/episodes/titles")) {
            JSONObject error = request(path, new JSONObject());
            assert error.getInt("code") == -1 && !error.getString("msg").isEmpty();
        }
        String url = "/api/douban/comments?";
        JSONObject result = request(url + "id=8888", null);
        JSONObject row = result.getJSONArray("comments").getJSONObject(0);
        assert result.getInt("total") == 26 && row.getInt("rating") == 4 && row.getInt("votes") == 18;
        assert row.getString("content").equals("看完了") && row.getString("uname").equals("阿青");
        assert calls.get(calls.size()-1).contains("/subject/8888/interests?start=0&count=20&order_by=hot");
        int before = calls.size();
        request(url + "id=8888", null);
        assert calls.size() == before;
        request(url + "id=8888&page=2&sort=latest", null);
        assert calls.get(calls.size()-1).contains("start=20&count=20&order_by=latest");
        String search = url + "title=" + URLEncoder.encode("测试剧", UTF_8) + "&year=2024";
        assert request(search, null).getString("subjectId").equals("8888");
        before = calls.size();
        request(search, null);
        assert calls.size() == before;
        JSONObject miss = request(url + "title=Unknown", null);
        assert !miss.getBoolean("ok") && miss.getJSONArray("comments").length() == 0;
        assert calls.get(calls.size()-1).startsWith("/j/subject_suggest");
    }

    private static void episodeTitles() throws Exception {
        String url = "/api/episodes/titles?name=" + URLEncoder.encode("庆余年 第二季", UTF_8) + "&year=2024&count=2";
        JSONObject result = request(url, null);
        JSONArray eps = result.getJSONArray("episodes");
        JSONObject wrongYear = request(url.replace("year=2024", "year=2012"), null);
        assert !wrongYear.getBoolean("hasTitles") && wrongYear.getJSONArray("episodes").length() == 0;
        assert result.getBoolean("hasTitles") && eps.length() == 5 : result;
        assert eps.getJSONObject(0).getString("title").equals("范闲死讯传遍全城") : result;
        assert eps.getJSONObject(0).getInt("ep") == 1;
        assert eps.getJSONObject(1).getString("title").equals("闯宫");
        assert eps.getJSONObject(2).getString("kind").equals("extra");
        assert eps.getJSONObject(3).getString("kind").equals("extra");
        assert eps.getJSONObject(4).getString("kind").equals("extra");
        assert calls.stream().noneMatch(p -> p.contains("bangumi/3"));
        int before = calls.size();
        request(url, null);
        assert calls.size() == before;
        JSONObject show = request("/api/episodes/titles?name=" + URLEncoder.encode("旅途", UTF_8) + "&year=2024&count=2", null);
        assert show.getJSONArray("episodes").getJSONObject(0).getString("kind").equals("pilot") : show;
    }

    private static void remote() throws Exception {
        String api = "/api/remote/";
        JSONObject room = request(api + "open", new JSONObject());
        String phone = request(api + "pair", new JSONObject().put("token", room.getString("pair"))).getString("token");
        JSONArray choices = new JSONArray();
        for (int i = 1; i <= 365; i++) {
            choices.put(new JSONObject().put("id", "1234567890123-" + i)
                    .put("label", "第" + i + "集 · 范闲死讯传遍全城，王启年投诚二皇子出卖范闲？"));
        }
        JSONObject state = new JSONObject().put("list", "选集").put("choices", choices);
        request(api + "poll", new JSONObject().put("token", room.getString("token")).put("state", state));
        JSONObject result = request(api + "status", new JSONObject().put("token", phone));
        assert result.getJSONObject("state").getJSONArray("choices").length() == 365;
    }

    public static void main(String[] args) {
        try {
            if (!DoubanSelfTest.class.desiredAssertionStatus()) throw new IllegalStateException("请使用 java -ea 启用断言");
            HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            String local = "http://127.0.0.1:" + stub.getAddress().getPort();
            stub.createContext("/", ex -> {
                String path = URLDecoder.decode(ex.getRequestURI().toString(), UTF_8).split("&apikey=")[0];
                calls.add(path);
                byte[] result = upstream(path).getBytes(UTF_8);
                ex.sendResponseHeaders(200, result.length);
                try (var out = ex.getResponseBody()) { out.write(result); }
            });
            stub.start();
            URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
                protected URLConnection openConnection(URL u) throws IOException {
                    if (!u.getHost().endsWith(".douban.com")) throw new IOException("offline");
                    return new URL(local + u.getFile()).openConnection();
                }
                protected URLConnection openConnection(URL u, Proxy p) throws IOException {
                    return openConnection(u);
                }
            });
            Path root = Path.of("").toAbsolutePath();
            while (root != null && !Files.isDirectory(root.resolve("server/host/src/shared"))) root = root.getParent();
            if (root == null) throw new IllegalStateException("请在猫窝仓库内运行");
            Path work = root.resolve("tmp/" + java.time.LocalDate.now() + "-douban");
            Path data = Files.createTempDirectory(Files.createDirectories(work), "douban-test");
            Files.writeString(data.resolve("policy.json"), new JSONObject().put("danmakuApi", local).toString());
            int port;
            try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
            base = "http://127.0.0.1:" + port;
            ApiServer.main(new String[]{"--bind=127.0.0.1", "--port=" + port, "--data-dir=" + data});
            discovery();
            filters();
            comments();
            episodeTitles();
            remote();
            System.out.println("PASS DoubanSelfTest");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }
}
