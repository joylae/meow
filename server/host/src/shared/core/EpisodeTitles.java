package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class EpisodeTitles {
    private static final Pattern NUMBER = Pattern.compile(
            "^(先导片|序章|第\\s*([0-9]+)\\s*[集期话回]|(?:EP?)?([0-9]{1,4})(?![0-9]))"
                    + "(?:\\s*[（(【]?([上中下])[）)】]?(?=$|[\\s:：.—·_-]))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTRA = Pattern.compile("^[上中下]?(?:还有|特别|超前)?(?:番外|花絮|彩蛋|预告|特辑|纯享|加更|未播|会员版|幕后|福利|抢先看|精编版)");
    private static final Pattern PLATFORM = Pattern.compile("^【[^】]*】\\s*|\\s*from\\s+[a-zA-Z0-9_]+$");
    public final JSONArray episodes = new JSONArray();
    public final int titled;
    public final boolean ordered;

    public EpisodeTitles(String name, JSONArray raw) throws Exception {
        String series = name.replaceFirst("\\s*第\\s*[一二三四五六七八九十0-9]+\\s*季$", "").trim();
        Pattern repeated = Pattern.compile("^《?" + Pattern.quote(series)
                + "(?:\\s*第\\s*[一二三四五六七八九十0-9]+\\s*季)?》?[\\s:：·—-]*");
        int useful = 0;
        int previous = -1;
        boolean ascending = true;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject item = raw.optJSONObject(i);
            if (item == null) continue;
            String text = PLATFORM.matcher(item.optString("episodeTitle").trim()).replaceAll("");
            text = repeated.matcher(text).replaceFirst("");
            Matcher m = NUMBER.matcher(text);
            boolean numbered = m.find();
            String label = numbered ? m.group().trim() : text;
            boolean pilot = label.startsWith("先导片") || label.startsWith("序章");
            String part = numbered && m.group(4) != null ? m.group(4) : "";
            int ep = !numbered || pilot ? 0 : Integer.parseInt(m.group(2) == null ? m.group(3) : m.group(2));
            String rest = text.substring(numbered ? m.end() : 0).replaceFirst("^[\\s:：·.—_-]+", "");
            boolean extra = !numbered || EXTRA.matcher(rest).find();
            String title = rest.replaceFirst("\\s*\\d{4}-\\d{2}-\\d{2}期$", "").trim();
            if (!numbered || title.matches("[0-9]+|正片|高清|蓝光|国语|中字")) title = "";
            if (!extra) {
                // 同一节目可能被平台按热度排列，先导片甚至出现在正片之后。
                int position = ep * 4 + " 上中下".indexOf(part);
                if (position <= previous) ascending = false;
                previous = position;
                if (!title.isEmpty()) useful++;
            }
            // 裸集号也占一个位置，过滤掉它会让先导片之后的整季错位。
            episodes.put(new JSONObject().put("kind", extra ? "extra" : pilot ? "pilot" : "main")
                    .put("ep", ep).put("part", part).put("label", label).put("title", title));
        }
        titled = useful;
        ordered = ascending;
    }
}
