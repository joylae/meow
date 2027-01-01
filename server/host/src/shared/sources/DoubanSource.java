package sources;

import core.Scrape;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 豆瓣（原生实现，**不依赖 spider.jar**）。
 *
 * <p><b>为什么是豆瓣</b>：它是"不内置 jar"时唯一还能让壳有内容的公开源——
 * 榜单/分类/详情全走明文 JSON，不需要登录、不需要播放地址。
 * 目标只有三条：首页榜单不空、热播榜不空、详情页有简介和海报。
 *
 * <p><b>接口来源</b>：肥猫 jar 里 {@code Douban} 小程序版接口（frodo）。
 * 实测三个必要条件，少一个就 403/400：
 * <ul>
 *   <li>{@code Host: frodo.douban.com}</li>
 *   <li>小程序 Referer（{@code servicewechat.com/wx2f...}）</li>
 *   <li>固定 apikey（公开的，在小程序包里）</li>
 * </ul>
 *
 * <p><b>本实现不做的</b>：搜索（jar 的豆瓣实现只有搜索，原生不实现 → 上层回退给 jar）、
 * 播放（豆瓣只提供元数据，没有线路）。
 *
 * <p><b>海报防盗链</b>：豆瓣图床裸请求回 418。这里**不在 url 上拼 {@code @Referer=}**，
 * 因为 {@code /api/proxy/image} 已按域名自动补豆瓣 Referer（见 {@code defaultRefererFor}）——
 * 拼了反而让 PosterStore 的 key 带上无意义的尾巴。
 */
public final class DoubanSource implements NativeSource {

    private static final String API = "https://frodo.douban.com/api/v2";
    private static final String KEY = "apikey=0ac44ae016490db2204ce0a042db2916";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/53.0.2785.143 Safari/537.36 MicroMessenger/7.0.9.501 "
                    + "NetType/WIFI MiniProgramEnv/Windows WindowsWechat";
    private static final String REFERER =
            "https://servicewechat.com/wx2f9b06c1de1ccfca/84/page-frame.html";

    private static final int PAGE_SIZE = 20;
    private static final int TV_BATCH_SIZE = 3 * PAGE_SIZE;
    private static final long TTL_MS = 10 * 60 * 1000L;
    /** 失败缓存：只挡"同一个 tab 连点几次"这种重复失败，不长期掩盖源站恢复 */
    private static final long FAIL_TTL_MS = 60 * 1000L;

    private static final String[][] TABS = {
            {"tv", "电视剧"}, {"movie", "电影"}, {"show", "综艺"}, {"anime", "动漫"}, {"short", "短剧"}, {"rank", "榜单"}
    };
    private static final String[][] RANKS = {
            {"tv_real_time_hotest", "实时热门剧集"}, {"movie_real_time_hotest", "实时热门电影"},
            {"tv_chinese_best_weekly", "华语口碑剧集"}, {"tv_global_best_weekly", "全球口碑剧集"},
            {"movie_weekly_best", "一周口碑电影"}, {"show_chinese_best_weekly", "国内口碑综艺"},
            {"show_global_best_weekly", "国外口碑综艺"}, {"movie_top250", "豆瓣电影 Top250"},
            {"movie_hot", "新片榜"}, {"movie_showing", "影院热映"},
            {"tv_hot", "近期热门剧集"}, {"show_hot", "近期热门综艺"}
    };

    private static JSONObject options(String key, String name, String items) throws Exception {
        String[] names = ("全部 " + items).split(" ");
        String[][] pairs = new String[names.length][];
        for (int i = 0; i < names.length; i++) pairs[i] = new String[]{names[i], names[i]};
        return group(key, name, pairs);
    }

    private static JSONArray browserFilters(String id) throws Exception {
        String genres;
        String regions = "华语 欧美 韩国 日本 中国大陆 中国香港 中国台湾 美国 英国 泰国 法国 德国 意大利 西班牙 印度 俄罗斯 加拿大 澳大利亚";
        switch (id) {
            case "movie": genres = "喜剧 爱情 动作 科幻 动画 悬疑 犯罪 惊悚 奇幻 冒险 历史 战争 恐怖 传记 音乐 歌舞 武侠 灾难 西部 纪录片 短片"; break;
            case "show": genres = "真人秀 脱口秀 音乐 歌舞"; break;
            case "anime":
                genres = "奇幻 科幻 喜剧 爱情 动作 冒险 剧情 悬疑 惊悚 家庭 历史 战争 音乐";
                regions = "日本 中国大陆 欧美 美国 韩国 中国香港 中国台湾 英国 法国";
                break;
            default: genres = "剧情 悬疑 喜剧 爱情 古装 科幻 犯罪 家庭 历史 武侠 动作 奇幻 惊悚 战争 冒险 传记 灾难 歌舞 音乐";
        }
        int year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        StringBuilder years = new StringBuilder();
        for (int i = 0; i < 6; i++) years.append(year - i).append(' ');
        years.append("2020年代 2010年代 2000年代 90年代 80年代 70年代 60年代 更早");
        return new JSONArray().put(options("genre", "类型", genres)).put(options("region", "地区", regions))
                .put(options("year", "年份", years.toString())).put(group("sort", "排序", new String[][]{
                        {"", "近期热度"}, {"T", "综合排序"}, {"R", "movie".equals(id) ? "首映时间" : "首播时间"}, {"S", "高分优先"}
                }));
    }

    private static JSONObject group(String key, String name, String[][] options) throws Exception {
        JSONArray values = new JSONArray();
        for (int i = 0; i < options.length; i++) {
            values.put(new JSONObject().put("n", options[i][1]).put("v", i == 0 ? "" : options[i][0]));
        }
        return new JSONObject().put("key", key).put("name", name).put("value", values);
    }

    /**
     * 响应缓存：tab 列表页 10 分钟。
     *
     * <p>为什么必须有：搜索页每次进页面都会拉一次热播榜，首页铺首屏会连续拉 2–3 页；
     * 没有缓存时每次切 tab/回页面都要打豆瓣，既慢又容易撞限流。
     * 用 {@code synchronizedMap} 是因为分发是多线程的（搜索并发）。
     */
    private static final Map<String, Cached> CACHE =
            java.util.Collections.synchronizedMap(new LinkedHashMap<String, Cached>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
                    return size() > 200;
                }
            });

    private static final class Cached {
        final String body;
        final long at;
        /** 成功结果；false = 上次抓失败了，只缓存很短时间 */
        final boolean ok;

        Cached(String body, long at, boolean ok) {
            this.body = body;
            this.at = at;
            this.ok = ok;
        }
    }

    private static Map<String, String> headers() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Host", "frodo.douban.com");
        h.put("Referer", REFERER);
        h.put("User-Agent", UA);
        h.put("Accept", "application/json");
        return h;
    }

    @Override
    public String home() {
        try {
            JSONArray cls = new JSONArray();
            JSONObject filters = new JSONObject();
            for (String[] t : TABS) {
                cls.put(new JSONObject().put("type_id", t[0]).put("type_name", t[1]));
                if (!"rank".equals(t[0])) filters.put(t[0], browserFilters(t[0]));
            }
            filters.put("rank", new JSONArray().put(group("list", "榜单", RANKS)));
            return new JSONObject().put("class", cls).put("filters", filters).toString();
        } catch (Throwable t) {
            return "{\"class\":[],\"filters\":{}}";
        }
    }

    @Override
    public String category(String id, String page, JSONObject filters) {
        String tid = normalizeTab(id);
        int p = Math.max(1, parseInt(page, 1));
        int start = (p - 1) * PAGE_SIZE;
        String path;
        if ("tv".equals(tid) || "movie".equals(tid) || "show".equals(tid) || "anime".equals(tid) || "short".equals(tid)) {
            try {
                if (filters == null) filters = new JSONObject();
                path = recommend(tid, filters);
                if ("tv".equals(tid) || "short".equals(tid)) {
                    String shortPath = "tv".equals(tid) ? recommend("short", filters) : null;
                    return tvCategory(path, shortPath, p, filters.optString("year").trim());
                }
            } catch (Exception e) {
                return toCategory("", p);
            }
        } else {
            if ("rank".equals(tid)) {
                tid = filters == null ? "" : filters.optString("list", "");
                if (tid.isEmpty()) tid = RANKS[0][0];
                boolean known = false;
                for (String[] rank : RANKS) {
                    if (rank[0].equals(tid)) known = true;
                }
                if (!known) return toCategory("", p);
            }
            if (!tid.matches("[A-Za-z0-9_]{1,64}")) return toCategory("", p);
            path = "/subject_collection/" + tid + "/items?";
        }
        String url = API + path + "start=" + start + "&count=" + PAGE_SIZE + "&" + KEY;
        return toCategory(fetch("c:" + path + p, url), p);
    }

    private static JSONObject tvBatch(String path, int start) throws Exception {
        String query = path + "start=" + start + "&count=" + TV_BATCH_SIZE;
        return new JSONObject(fetch("batch:" + query, API + query + "&" + KEY));
    }

    private static String tvCategory(String path, String shortPath, int page, String year) throws Exception {
        Set<String> seen = new HashSet<>();
        JSONArray list = new JSONArray();
        boolean exactYear = year.matches("[0-9]{4}");
        boolean supplement = false;
        int currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        int kept = 0, start = 0, shortStart = 0, shortTotal = shortPath == null ? 0 : Integer.MAX_VALUE;
        while (true) {
            // 部分短剧没有「短片」类型。按同样的筛选和排序比对 ID，避免首屏拉完整个短剧片单。
            while (shortStart < shortTotal && shortStart < start + TV_BATCH_SIZE) {
                JSONObject shorts = tvBatch(shortPath, shortStart);
                JSONArray rows = shorts.getJSONArray("items");
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row != null) seen.add(row.optString("id"));
                }
                shortStart += rows.length();
                shortTotal = rows.length() == 0 ? 0 : shorts.optInt("total");
            }
            JSONObject data;
            try {
                data = tvBatch(path, start);
            } catch (Exception e) {
                if (supplement) return categoryResult(list, page, kept);
                throw e;
            }
            JSONArray items = data.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null || (shortPath != null && excludeFromTv(item, currentYear))) continue;
                JSONObject vod = toItem(item);
                if (vod == null || !seen.add(vod.getString("vod_id"))) continue;
                // 豆瓣按首播排序时，年份标签仍可能召回其他年份的待播剧。
                if (exactYear && vod.has("vod_year") && !year.equals(vod.getString("vod_year"))) continue;
                if (kept / PAGE_SIZE == page - 1) list.put(vod);
                kept++;
            }
            start += items.length();
            int remaining = data.optInt("total") - start;
            if (items.length() == 0 || remaining <= 0) {
                // 按首播排序时，豆瓣前 500 条可能几乎全是短剧。保留已有结果，再从有平台的片单补齐。
                if (shortPath == null || !exactYear || supplement || kept >= PAGE_SIZE || kept == start) {
                    return categoryResult(list, page, kept);
                }
                supplement = true;
                path += "playable=1&";
                start = 0;
                continue;
            }
            if (kept > (long) page * PAGE_SIZE) return categoryResult(list, page, kept + remaining);
        }
    }

    private static boolean excludeFromTv(JSONObject item, int currentYear) {
        String subtitle = item.optString("card_subtitle");
        if (subtitle.contains("短片") || subtitle.contains("短剧")) return true;
        JSONArray tags = item.optJSONArray("tags");
        for (int i = 0; tags != null && i < tags.length(); i++) {
            JSONObject tag = tags.optJSONObject(i);
            if (tag != null && tag.optString("name").contains("短剧")) return true;
        }
        // 大陆新剧中有未标类型的短剧，豆瓣尚无评分和播放平台时先从电视剧隐藏。
        if (!subtitle.contains("中国大陆") || score(item) > 0 || item.optInt("vendor_count") > 0
                || item.optBoolean("has_linewatch")) return false;
        int year = item.optInt("year");
        if (year == 0) year = parseInt(yearOf(subtitle), 0);
        return year == currentYear || year == currentYear - 1;
    }

    private static String recommend(String tid, JSONObject f) throws Exception {
        boolean movie = "movie".equals(tid);
        String fixedForm = "anime".equals(tid) ? "动画" : "short".equals(tid) ? "短剧" : "";
        String genre = f.optString("genre", "").trim();
        String region = f.optString("region", "").trim();
        String sort = f.optString("sort", "");
        if (!sort.matches("[TRS]")) sort = "U";
        JSONObject selected = new JSONObject();
        String type = movie ? "" : "show".equals(tid) ? "综艺" : "电视剧";
        if (!movie) selected.put("类型", type);
        if (!fixedForm.isEmpty()) selected.put("形式", fixedForm);
        else if (!genre.isEmpty()) selected.put(movie ? "类型" : "形式", genre);
        if (!region.isEmpty()) selected.put("地区", region);
        // 仅设置类别时，按年份查电视剧仍会混入综艺。
        StringBuilder tags = new StringBuilder(fixedForm.isEmpty() ? type : fixedForm);
        for (String tag : new String[]{genre, region, f.optString("year", "").trim()}) {
            if (tag.isEmpty()) continue;
            if (tags.length() > 0) tags.append(',');
            tags.append(tag);
        }
        return (movie ? "/movie" : "/tv") + "/recommend?sort=" + sort
                + "&selected_categories=" + java.net.URLEncoder.encode(selected.toString(), "UTF-8")
                + "&tags=" + java.net.URLEncoder.encode(tags.toString(), "UTF-8") + "&";
    }

    /**
     * 详情。id 是豆瓣条目 id；兼容 jar 搜索产出的 {@code msearch:<id>} 前缀
     * （用户可能从"豆瓣搜索"结果点进来）。
     */
    @Override
    public String detail(String id) {
        String sid = strip(id);
        if (sid.isEmpty()) return "{\"list\":[]}";
        JSONObject d = fetchDetail(sid);
        if (d == null) return "{\"list\":[]}";
        try {
            JSONObject v = new JSONObject();
            v.put("vod_id", sid);
            v.put("vod_name", d.optString("title", ""));
            v.put("vod_pic", pic(d));
            // vod_content 会被前端剥掉 HTML 标签后原样展示；intro 本身就是纯文本
            String intro = d.optString("intro", "");
            if (intro.trim().isEmpty()) intro = d.optString("card_subtitle", "");
            v.put("vod_content", intro.trim());
            v.put("vod_year", d.optString("year", ""));
            double sc = score(d);
            if (sc > 0 && sc <= 10) v.put("vod_score", String.format(java.util.Locale.US, "%.1f", sc));
            v.put("vod_area", first(d.optJSONArray("countries")));
            v.put("vod_remarks", d.optString("episodes_info", ""));
            v.put("vod_director", names(d.optJSONArray("directors"), 2));
            v.put("vod_actor", names(d.optJSONArray("actors"), 6));
            /*
             * 空的 play_from/play_url 是**有意**的：豆瓣没有线路。
             * 前端据此显示「该片暂无播放源」，但海报/简介/年份照常渲染——
             * 这正是"没 jar 时详情页也有内容"要的效果。
             */
            v.put("vod_play_from", "");
            v.put("vod_play_url", "");
            JSONObject out = new JSONObject();
            out.put("list", new JSONArray().put(v));
            return out.toString();
        } catch (Throwable t) {
            return "{\"list\":[]}";
        }
    }

    // ---------------------------------------------------------------- 内部

    public static JSONObject comments(String id, String order, int page) throws Exception {
        String sort = "latest".equals(order) ? "latest" : "hot";
        JSONArray items = new JSONArray();
        JSONObject out = new JSONObject().put("ok", false).put("subjectId", "").put("total", 0)
                .put("page", 1).put("sort", sort).put("comments", items);
        if (!id.matches("[0-9]{4,12}")) return out;
        String url = API + "/subject/" + id + "/interests?start=" + (page - 1) * PAGE_SIZE
                + "&count=" + PAGE_SIZE + "&order_by=" + sort + "&" + KEY;
        String body = fetch("dbcmt:" + id + ":" + sort + ":" + page, url);
        if (body.isEmpty()) return out;
        JSONObject data = new JSONObject(body);
        JSONArray interests = data.optJSONArray("interests");
        if (interests == null) return out;
        for (int i = 0; i < interests.length(); i++) {
            JSONObject row = interests.optJSONObject(i);
            if (row == null || row.optString("comment", "").trim().isEmpty()) continue;
            JSONObject user = row.optJSONObject("user");
            JSONObject rating = row.optJSONObject("rating");
            items.put(new JSONObject().put("id", row.optString("id"))
                    .put("uname", user == null ? "" : user.optString("name"))
                    .put("avatar", user == null ? "" : user.optString("avatar"))
                    .put("rating", rating == null ? 0 : rating.optInt("value"))
                    .put("votes", row.optInt("vote_count")).put("time", row.optString("create_time"))
                    .put("location", row.optString("ip_location")).put("content", row.optString("comment")));
        }
        return out.put("ok", true).put("subjectId", id).put("page", page).put("total", data.optInt("total"));
    }

    private static String normalizeTab(String id) {
        String t = id == null ? "" : id.trim();
        if (t.isEmpty()) return TABS[0][0];
        if ("tv_all".equals(t)) return "tv";
        if ("movie_all".equals(t)) return "movie";
        return "hot_gaia".equals(t) ? "movie_hot" : t;
    }

    private static String fetch(String key, String url) {
        Cached c = CACHE.get(key);
        long now = System.currentTimeMillis();
        if (c != null && now - c.at < (c.ok ? TTL_MS : FAIL_TTL_MS)) return c.body;
        String body;
        try {
            body = Scrape.fetchText(url, headers(), 6_000, 9_000);
        } catch (Throwable t) {
            // 拿不到就返回空串：调用方会产出空列表，不会把整个请求变成 500
            body = "";
        }
        /*
         * 失败也缓存（60 秒），只是短得多。
         *
         * 豆瓣下线一个集合后是稳定 404（如 hot_gaia），失败不缓存的话
         * 每次切 tab / 回首页都要重连一次、白等 6 秒超时。
         */
        CACHE.put(key, new Cached(body, now, !body.isEmpty()));
        return body;
    }

    private static JSONObject fetchDetail(String sid) {
        String key = "d:" + sid;
        Cached c = CACHE.get(key);
        long now = System.currentTimeMillis();
        if (c != null && now - c.at < TTL_MS) {
            try {
                return new JSONObject(c.body);
            } catch (Throwable ignored) {
            }
        }
        // 不知道类型：电影优先，再试剧集。错的类型会回 404 或没有 title 的错误体。
        for (String kind : new String[]{"movie", "tv"}) {
            String body;
            try {
                body = Scrape.fetchText(API + "/" + kind + "/" + sid + "?" + KEY,
                        headers(), 6_000, 9_000);
            } catch (Throwable t) {
                continue;
            }
            try {
                JSONObject o = new JSONObject(body);
                if (o.optString("title", "").isEmpty()) continue;
                if (o.has("intro") || o.has("pic") || o.has("card_subtitle")) {
                    CACHE.put(key, new Cached(body, now, true));
                    return o;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String toCategory(String body, int p) {
        JSONArray list = new JSONArray();
        int total = 0;
        try {
            JSONObject d = new JSONObject(body);
            total = d.optInt("total", 0);
            JSONArray items = d.optJSONArray("subject_collection_items");
            if (items == null) items = d.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    JSONObject v = toItem(it);
                    if (v != null) list.put(v);
                }
            }
        } catch (Throwable ignored) {
        }
        return categoryResult(list, p, total);
    }

    private static String categoryResult(JSONArray list, int p, int total) {
        try {
            JSONObject out = new JSONObject();
            out.put("page", p);
            // 有 total 才能给出真实页数：HomeView 靠 pagecount 停止补屏，
            // 恒为 0 时它会一路补到第 20 页（20 次请求）。
            out.put("pagecount", total > 0 ? (total + PAGE_SIZE - 1) / PAGE_SIZE : (list.length() > 0 ? p + 1 : 0));
            out.put("limit", PAGE_SIZE);
            out.put("total", total);
            out.put("list", list);
            return out.toString();
        } catch (Throwable t) {
            return "{\"list\":[]}";
        }
    }

    private static JSONObject toItem(JSONObject it) {
        String id = it.optString("id", "").trim();
        String name = it.optString("title", "").trim();
        if (id.isEmpty() || name.isEmpty()) return null;
        /*
         * 过滤非条目：/recommend 会把「片单」和广告位混进 items 里
         * （实测 sort=T 的 4 条里就有 1 playlist + 1 ad），它们的 id/title 看着正常，
         * 但没有海报 → 卡片是空色块，点进去也没有详情。宁可少一条。
         */
        String type = it.optString("type", it.optString("item_type", ""));
        if ("chart".equals(type) || "playlist".equals(type) || "ad".equals(type) || "ads".equals(type)) return null;
        try {
            JSONObject v = new JSONObject();
            v.put("vod_id", id);
            v.put("vod_name", name);
            String p = pic(it);
            if (p.isEmpty()) return null;
            v.put("vod_pic", p);
            /*
             * 卡片角标：剧集类给「29集全」，电影类没有集数就退到评分。
             * 两者都没有时干脆不写 —— 空角标会在海报上留一个空色块。
             *
             * ★ 2026-11-12：评分另起一个 vod_score 字段。原因是剧集的
             *   episodes_info 已经有内容，评分被这行逻辑丢掉，前端就永远
             *   看不到「8.1 + 30集全」同时出现。remarks 的兜底保留，是为了
             *   还没升级的老客户端（它们只认 remarks）。
             */
            double sc = score(it);
            if (sc > 0) v.put("vod_score", String.format(java.util.Locale.US, "%.1f", sc));
            String remark = it.optString("episodes_info", "").trim();
            if (remark.isEmpty() && sc > 0) remark = String.format(java.util.Locale.US, "%.1f", sc);
            if (!remark.isEmpty()) v.put("vod_remarks", remark);
            String year = it.optString("year", "").trim();
            if (year.isEmpty()) year = yearOf(it.optString("card_subtitle", ""));
            if (!year.isEmpty()) v.put("vod_year", year);
            return v;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 海报：三种 item 形状各不一样，按命中顺序取。 */
    private static String pic(JSONObject it) {
        JSONObject pic = it.optJSONObject("pic");
        if (pic != null) {
            String s = pic.optString("normal", "");
            if (s.isEmpty()) s = pic.optString("large", "");
            if (!s.isEmpty()) return s;
        }
        String s = it.optString("cover_url", "");
        if (!s.isEmpty()) return s;
        JSONObject cover = it.optJSONObject("cover");
        if (cover != null) {
            s = cover.optString("url", "");
            if (!s.isEmpty()) return s;
        }
        JSONArray photos = it.optJSONArray("photos");
        if (photos != null && photos.length() > 0) return photos.optString(0, "");
        return "";
    }

    private static double score(JSONObject it) {
        JSONObject r = it.optJSONObject("rating");
        return r == null ? 0 : r.optDouble("value", 0);
    }

    private static String first(JSONArray arr) {
        if (arr == null || arr.length() == 0) return "";
        return arr.optString(0, "");
    }

    /** 详情里的演员/导演是 [{name:...}]，列表里的 actors 是纯字符串数组。 */
    private static String names(JSONArray arr, int max) {
        if (arr == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length() && i < max; i++) {
            JSONObject o = arr.optJSONObject(i);
            String n = o == null ? arr.optString(i, "") : o.optString("name", "");
            if (n == null || n.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(n.trim());
        }
        return sb.toString();
    }

    /** {@code "2026 / 中国大陆 / 剧情"} 的第一个 4 位年份。 */
    private static String yearOf(String cardSubtitle) {
        String s = cardSubtitle == null ? "" : cardSubtitle;
        for (int i = 0; i + 4 <= s.length(); i++) {
            boolean ok = true;
            for (int k = 0; k < 4; k++) {
                char ch = s.charAt(i + k);
                if (ch < '0' || ch > '9') {
                    ok = false;
                    break;
                }
            }
            if (!ok) continue;
            String y = s.substring(i, i + 4);
            int n = parseInt(y, 0);
            if (n >= 1900 && n <= 2100) return y;
        }
        return "";
    }

    private static String strip(String id) {
        String s = id == null ? "" : id.trim();
        if (s.startsWith("msearch:")) s = s.substring("msearch:".length()).trim();
        return s;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s == null ? "" : s.trim());
        } catch (Throwable t) {
            return def;
        }
    }
}
