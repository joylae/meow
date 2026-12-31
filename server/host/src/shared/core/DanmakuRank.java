package core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 弹幕候选的统一归一化与评分。
 *
 * <p>自动标题搜索和手动搜索原先各有一套评分（{@code danmakuCandidateScore} /
 * {@code danmakuSearchTitleRank}），权重和维度会漂移。这里把片名、年份、季号、
 * 集数覆盖、类型和衍生内容统一成一份纯函数，供两条链路共同调用；不依赖网络，
 * 便于自测覆盖边界。
 */
public final class DanmakuRank {

    public static final int REJECT = -1000;

    private static final String[] SPINOFF_WORDS = {
            "解说", "解析", "解读", "拆解", "赏析", "纪录片", "幕后",
            "讲解", "细说", "预告", "花絮", "特辑", "揭秘", "规则怪谈", "学者",
            "晚会", "混剪", "盘点", "速看", "合集", "片段", "彩蛋", "吐槽",
            "影评", "反应", "reaction", "采访", "访谈", "发布会"
    };

    private static final String[] VARIANT_WORDS = {
            "美版", "日版", "韩版", "泰版", "港版", "台版", "翻拍", "新版", "重制版"
    };

    private static final String[] DERIVATIVE_REST = {
            "番外", "外传", "续集", "前传", "特别篇", "衍生"
    };

    private static final Pattern PLATFORM_SUFFIX = Pattern.compile(
            "\\s*[·•]\\s*(?:腾疼|爱爱|悠悠|哔哔|茫茫|采集站|自建|聚合站?|搜狐|咪咕|乐视|西瓜|人人|韩剧|巴哈|弹弹|Animeko|360)\\s*$");

    private static final Pattern EPISODE_SUFFIX = Pattern.compile(
            "\\s*(?:第\\s*\\d{1,4}\\s*[集话話期回]|(?i)(?:EP?|S\\d{1,2}E)\\s*\\d{1,4})\\b.*$");

    private static final Pattern FONGMY_EPISODE_REST = Pattern.compile(
            "\\s+[-—]\\s+(?:【[^】]{1,8}】\\s*)?(?:\\d{1,4}\\s*[:：].*|第\\s*\\d{1,4}\\s*[集话話期回].*|(?i)EP?\\s*\\d+.*)$");

    private static final Pattern YEAR_PATTERN = Pattern.compile(
            "(?<![0-9])(19[9][0-9]|20[0-9]{2})(?![0-9])");

    private static final Pattern SEASON_PATTERN = Pattern.compile(
            "第\\s*([一二三四五六七八九十\\d]+)\\s*[季部]");

    private static final Pattern SEASON_EN_PATTERN = Pattern.compile(
            "(?i)(?:season\\s*(\\d+)|\\bS(\\d{1,2})\\b)");

    private DanmakuRank() {
    }

    /** 片名归一：去年份/括号别名、去季号、去标点空白（用于跨源比较）。 */
    public static String normTitleKey(String s) {
        if (s == null) return "";
        String t = s;
        t = t.replaceAll("[（(][^）)]{0,20}[)）]", " ");
        t = t.replaceAll("第\\s*[一二三四五六七八九十\\d]+\\s*[季部]", " ");
        t = t.replaceAll("(?i)\\b(?:season|s)\\s*\\d+\\b", " ");
        t = t.replaceAll("[《》\\[\\]【】:：·,，.。!！?？\\-—_/\\\\|\\s]", "");
        return t.trim();
    }

    /** 去掉【类型】、from 平台等元信息，保留年份供比较键处理。 */
    public static String stripAnimeMeta(String raw) {
        if (raw == null) return "";
        String t = raw;
        int i = t.indexOf("【");
        if (i > 0) t = t.substring(0, i);
        int j = t.indexOf(" from ");
        if (j > 0) t = t.substring(0, j);
        return t.trim();
    }

    /** 候选比较键：只删年份括号与季号，保留版本标记（美版/粤语版）参与变体惩罚。 */
    public static String candidateNameKey(String title) {
        if (title == null) return "";
        String t = stripAnimeMeta(title);
        t = t.replaceAll("[\\(（]\\s*(?:19|20)\\d{2}\\s*[\\)）]", "");
        t = t.replaceAll("第\\s*[一二三四五六七八九十\\d]+\\s*[季部]", "");
        t = t.replaceAll("(?i)\\bseason\\s*\\d+\\b", "");
        t = t.replaceAll("[《》\\[\\]【】:：·,，.。!！?？\\-—_/\\\\|\\s]", "");
        return t.trim();
    }

    /**
     * 从候选项全名里取“剧集标题”，用于统一评分。
     *
     * <p>候选全名可能混着年份、类型标签、from 平台、Fongmi 集名和分集标题；
     * 直接拿整串做完全匹配会把所有分集都判成“前缀”，不同集之间也就无法比较。
     */
    public static String seriesTitleOf(String rawName) {
        if (rawName == null) return "";
        String t = stripAnimeMeta(rawName);
        t = PLATFORM_SUFFIX.matcher(t).replaceFirst("");
        t = FONGMY_EPISODE_REST.matcher(t).replaceFirst("");
        t = EPISODE_SUFFIX.matcher(t).replaceFirst("");
        t = t.replaceAll("\\s+", " ").trim();
        return t;
    }

    /** 从标题/日期里抠四位年份（1990–2099）；取不到返回 0。 */
    public static int parseYearOf(String s) {
        if (s == null || s.isEmpty()) return 0;
        Matcher m = YEAR_PATTERN.matcher(s);
        while (m.find()) {
            try {
                int y = Integer.parseInt(m.group(1));
                if (y >= 1990 && y <= 2099) return y;
            } catch (NumberFormatException ignored) {
            }
        }
        return 0;
    }

    /** 中文数字转换（季号 1–20，兼容阿拉伯数字）。 */
    public static int cnNum(String s) {
        if (s == null || s.isEmpty()) return 0;
        if (s.matches("\\d+")) {
            try {
                return Integer.parseInt(s);
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        String digits = "零一二三四五六七八九十";
        if ("十".equals(s)) return 10;
        if (s.length() == 1) {
            int i = digits.indexOf(s);
            return i < 0 ? 0 : i;
        }
        if (s.length() == 2 && s.startsWith("十")) {
            int i = digits.indexOf(s.charAt(1));
            return i < 0 ? 0 : 10 + i;
        }
        if (s.length() == 2 && s.endsWith("十")) {
            int i = digits.indexOf(s.charAt(0));
            return i < 0 ? 0 : i * 10;
        }
        if (s.length() == 3 && s.charAt(1) == '十') {
            int a = digits.indexOf(s.charAt(0));
            int b = digits.indexOf(s.charAt(2));
            return a < 0 || b < 0 ? 0 : a * 10 + b;
        }
        return 0;
    }

    /** 抽取季号（第2季 / 第二季 / Season 2 / S2）。 */
    public static int extractSeasonNo(String title) {
        if (title == null) return 0;
        Matcher m = SEASON_PATTERN.matcher(title);
        if (m.find()) return cnNum(m.group(1));
        Matcher e = SEASON_EN_PATTERN.matcher(title);
        if (e.find()) {
            try {
                String g = e.group(1) != null ? e.group(1) : e.group(2);
                return Integer.parseInt(g);
            } catch (Exception ignored) {
                return 0;
            }
        }
        return 0;
    }

    /** 标题里的【类型】（danmu_api 的 animeTitle 带这个标记）。 */
    public static String animeTypeFromTitle(String raw) {
        if (raw == null) return "";
        Matcher m = Pattern.compile("【([^】]{1,6})】").matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    /** 把各种来源的类型写法归一成评分使用的四类；无法识别返回空串。 */
    public static String normalizeType(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) return "";
        if (t.contains("电视剧")) return "电视剧";
        if (t.contains("动漫") || t.contains("动画")) return "动漫";
        if (t.contains("电影") || t.contains("影片")) return "电影";
        if (t.contains("综艺")) return "综艺";
        return "";
    }

    public static boolean isSpinoffAnime(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        for (String b : SPINOFF_WORDS) {
            if (raw.contains(b)) return true;
        }
        return false;
    }

    public static boolean isVariantAnime(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        for (String v : VARIANT_WORDS) {
            if (raw.contains(v)) return true;
        }
        return false;
    }

    public static boolean isDerivativeRest(String rest) {
        if (rest == null || rest.isEmpty()) return false;
        if (rest.startsWith("之")) return true;
        for (String m : DERIVATIVE_REST) {
            if (rest.contains(m)) return true;
        }
        return false;
    }

    /** 两个归一化片名的最长公共子串长度。 */
    public static int longestCommonLen(String a, String b) {
        int best = 0;
        if (a == null || b == null) return 0;
        for (int i = 0; i < a.length(); i++) {
            for (int j = i + best + 1; j <= a.length(); j++) {
                if (b.contains(a.substring(i, j))) best = j - i;
                else break;
            }
        }
        return best;
    }

    /** 年份排序等级：同年 0、未知 1、错年 2；未指定年份时全部视为 0。 */
    public static int yearRank(int candidateYear, int wantYear) {
        if (wantYear <= 0) return 0;
        if (candidateYear <= 0) return 1;
        return candidateYear == wantYear ? 0 : 2;
    }

    public static boolean isKnownWrongYear(int candidateYear, int wantYear) {
        return wantYear > 0 && candidateYear > 0 && candidateYear != wantYear;
    }

    /**
     * 片名匹配档位：0 完全一致，1 前缀/包含/反向包含，2 其他（仅用于展示筛选，
     * 评分内部仍由 {@link #scoreSeries} 做更细的公共子串与变体惩罚）。
     */
    public static int titleTier(String queryTitle, String candidateTitle) {
        String a = candidateNameKey(queryTitle);
        String b = candidateNameKey(candidateTitle);
        if (a.isEmpty() || b.isEmpty()) return 2;
        if (a.equals(b)) return 0;
        if (b.startsWith(a) || b.contains(a) || (a.contains(b) && b.length() >= 2)) return 1;
        return 2;
    }

    /**
     * 统一候选评分：分数越高越可信，完全不相关返回 {@link #REJECT}。
     *
     * <p>沿用线上已经验证过的权重，但把原先分散在两套函数里的维度合并：
     * 片名、季号、衍生内容、版本变体、集数覆盖、年份、类型。年份的硬过滤仍由
     * 调用方根据“双方都已知且不相等”决定，这里只做降权。
     */
    public static int scoreSeries(String queryTitle, String candidateTitle, int candidateYear,
                                  int episodeCount, int wantEp, int wantYear, String candidateType) {
        String a = candidateNameKey(queryTitle);
        String b = candidateNameKey(candidateTitle);
        if (a.isEmpty() || b.isEmpty()) return REJECT;

        int score;
        if (a.equals(b)) {
            score = 120;
        } else if (b.startsWith(a)) {
            String rest = b.substring(a.length());
            score = isDerivativeRest(rest) ? 55 : 90;
        } else if (b.contains(a)) {
            score = 55;
        } else if (a.contains(b) && b.length() >= 2) {
            score = 55;
        } else {
            int common = longestCommonLen(a, b);
            if (common < Math.max(2, Math.min(4, a.length()))) return REJECT;
            score = common * 6;
        }

        if (isSpinoffAnime(candidateTitle)) score -= 260;
        if (isVariantAnime(candidateTitle)) score -= 80;

        int wantSeason = extractSeasonNo(queryTitle);
        int gotSeason = extractSeasonNo(candidateTitle);
        if (wantSeason > 0) {
            if (gotSeason == wantSeason) score += 80;
            else if (gotSeason == 0) score -= 30;
            else score -= 120;
        } else if (gotSeason > 0) {
            score -= gotSeason * 5;
        }

        if (episodeCount > 0) {
            score += Math.min(20, Math.max(0, episodeCount) / 5);
            if (wantEp > 0) {
                if (episodeCount < wantEp) score -= 320;
                else score += 45;
            }
        }

        if (wantYear > 0 && candidateYear > 0) {
            score += candidateYear == wantYear ? 80 : -150;
        }

        String type = normalizeType(candidateType);
        if (type.isEmpty()) type = normalizeType(animeTypeFromTitle(candidateTitle));
        if ("电视剧".equals(type)) score += 60;
        else if ("动漫".equals(type)) score += 20;
        else if ("电影".equals(type)) score -= 60;
        else if ("综艺".equals(type)) score -= 120;

        return score;
    }

    /** 是否为文案/标题上明确应默认隐藏的衍生或非正片候选。 */
    public static boolean isDerivativeCandidate(String seriesTitle, String rawTitle) {
        return isSpinoffAnime(seriesTitle) || isSpinoffAnime(rawTitle);
    }

    /**
     * 结合查询片名判断衍生候选：除了解说/预告等非正片词，也包括
     * 「查询名 + 之/番外/外传/续集/前传…」这类另一个故事的衍生剧。
     */
    public static boolean isDerivativeCandidate(String queryTitle, String seriesTitle, String rawTitle) {
        if (isDerivativeCandidate(seriesTitle, rawTitle)) return true;
        String a = candidateNameKey(queryTitle);
        String b = candidateNameKey(rawTitle);
        if (a.isEmpty() || b.isEmpty()) return false;
        if (b.startsWith(a) && isDerivativeRest(b.substring(a.length()))) return true;
        return b.contains(a) && isDerivativeRest(b.substring(b.indexOf(a) + a.length()));
    }

    /** 读自动源在选定候选时留下的元数据，供跨源竞争与诊断使用。 */
    public static final class CandidateInfo {
        public String title = "";
        public int year;
        public int episode;
        public int episodeCount;
        public String type = "";

        public CandidateInfo() {
        }

        public CandidateInfo(String title, int year, int episode, int episodeCount, String type) {
            this.title = title == null ? "" : title;
            this.year = year;
            this.episode = episode;
            this.episodeCount = episodeCount;
            this.type = type == null ? "" : type;
        }
    }
}
