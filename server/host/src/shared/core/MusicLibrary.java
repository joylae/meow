package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 音乐库：来源配置、本地扫描索引、用户状态（收藏/歌单/历史/下载）。
 *
 * <p>原则：
 * <ul>
 *   <li>只把曲目 ID 与相对路径留在索引里；绝对路径来自已登记来源根，播放前用
 *       canonical path 校验仍在该根内，防止标签/接口被拿来读任意文件。</li>
 *   <li>配置、索引、用户状态分三个 JSON 文件，重扫只覆盖索引，不影响歌单/收藏。</li>
 *   <li>所有读写都走 {@link DataPaths}，不写相对路径；坏 JSON 当空处理，不阻塞启动。</li>
 * </ul>
 */
public final class MusicLibrary {

    private static final String CONFIG_FILE = "music-library.json";
    private static final String INDEX_FILE = "music-index.json";
    private static final String STATE_FILE = "music-state.json";
    private static final String LX_FILE = "music-lx-sources.json";
    private static final String DOWNLOAD_DIR = "music-cache/downloads";
    private static final String LYRIC_DIR = "music-cache/lyrics";

    private static final Object LOCK = new Object();
    private static final Object SCAN_LOCK = new Object();
    private static final AtomicInteger DOWNLOAD_SEQ = new AtomicInteger(1);
    private static final Set<String> AUDIO_EXT = new HashSet<>(java.util.Arrays.asList(
            "mp3", "flac", "m4a", "wav", "ogg", "opus", "aac", "wma", "ape"));
    private static final Set<String> VIDEO_EXT = new HashSet<>(java.util.Arrays.asList(
            "mp4", "mkv", "mov", "ts", "webm", "avi", "flv", "m2ts"));
    private static final Set<String> LYRIC_EXT = new HashSet<>(java.util.Arrays.asList("lrc", "lrcx"));

    private MusicLibrary() {
    }

    // ------------------------------------------------------------ 基础读写

    private static JSONObject parseObject(String raw) throws Exception {
        if (raw == null || raw.trim().isEmpty()) return new JSONObject();
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            System.out.println("[music] bad json, treated as empty: " + e.getMessage());
            return new JSONObject();
        }
    }

    private static JSONArray arr(JSONObject o, String key) throws Exception {
        JSONArray a = o.optJSONArray(key);
        if (a == null) {
            a = new JSONArray();
            o.put(key, a);
        }
        return a;
    }

    public static JSONObject loadConfig() throws Exception {
        JSONObject o = parseObject(DataPaths.read(CONFIG_FILE));
        if (!o.has("version")) o.put("version", 1);
        arr(o, "sources");
        return o;
    }

    private static JSONObject loadIndex() throws Exception {
        JSONObject o = parseObject(DataPaths.read(INDEX_FILE));
        arr(o, "tracks");
        return o;
    }

    public static JSONObject loadState() throws Exception {
        JSONObject o = parseObject(DataPaths.read(STATE_FILE));
        if (!o.has("version")) o.put("version", 1);
        arr(o, "favorites");
        arr(o, "playlists");
        arr(o, "history");
        arr(o, "downloads");
        return o;
    }

    private static void saveState(JSONObject o) throws Exception {
        DataPaths.write(STATE_FILE, o.toString());
    }

    private static JSONObject loadLx() throws Exception {
        JSONObject o = parseObject(DataPaths.read(LX_FILE));
        if (!o.has("version")) o.put("version", 1);
        arr(o, "sources");
        return o;
    }

    private static void saveLx(JSONObject o) throws Exception {
        DataPaths.write(LX_FILE, o.toString());
    }

    private static String sha1(String s) throws Exception {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(String.valueOf(s).hashCode());
        }
    }

    private static String randomId(String prefix) throws Exception {
        return prefix + sha1(System.currentTimeMillis() + ":" + Math.random()).substring(0, 12);
    }

    private static String jsonStr(JSONObject o, String key, String def) throws Exception {
        String s = o == null ? "" : o.optString(key, "");
        return s == null || s.trim().isEmpty() ? def : s.trim();
    }

    private static String extOf(String name) throws Exception {
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    private static String stemOf(String name) throws Exception {
        int i = name.lastIndexOf('.');
        return i < 0 ? name : name.substring(0, i);
    }

    // ------------------------------------------------------------ 来源

    public static JSONArray sourcesOut() throws Exception {
        JSONObject cfg = loadConfig();
        return cfg.optJSONArray("sources");
    }

    public static JSONObject addSource(JSONObject body) throws Exception {
        String rawPath = jsonStr(body, "path", "");
        if (rawPath.isEmpty()) return err("miss_path", "请填写音乐目录（本机/设备上的绝对路径）");
        File dir = new File(rawPath);
        String canonical;
        try {
            canonical = dir.getCanonicalPath();
        } catch (Exception e) {
            canonical = dir.getAbsolutePath();
        }
        if (!new File(canonical).isDirectory()) {
            return err("not_directory", "目录不存在或不可访问：" + canonical);
        }
        synchronized (LOCK) {
            JSONObject cfg = loadConfig();
            JSONArray sources = arr(cfg, "sources");
            for (int i = 0; i < sources.length(); i++) {
                JSONObject s = sources.optJSONObject(i);
                if (s == null) continue;
                String p = s.optString("path", "");
                try {
                    if (new File(p).getCanonicalPath().equals(canonical)) {
                        return ok("source", s);
                    }
                } catch (Exception ignored) {
                }
            }
            String name = jsonStr(body, "name", new File(canonical).getName());
            if (name.isEmpty()) name = "音乐目录";
            String id = "ms-" + sha1(canonical).substring(0, 10);
            JSONObject src = new JSONObject();
            src.put("id", id);
            src.put("name", name);
            src.put("type", "local");
            src.put("path", canonical);
            src.put("addedAt", System.currentTimeMillis());
            sources.put(src);
            cfg.put("sources", sources);
            DataPaths.write(CONFIG_FILE, cfg.toString());
            return ok("source", src);
        }
    }

    public static JSONObject deleteSource(String id) throws Exception {
        synchronized (LOCK) {
            JSONObject cfg = loadConfig();
            JSONArray sources = arr(cfg, "sources");
            JSONArray next = new JSONArray();
            boolean removed = false;
            for (int i = 0; i < sources.length(); i++) {
                JSONObject s = sources.optJSONObject(i);
                if (s != null && id.equals(s.optString("id", ""))) {
                    removed = true;
                } else if (s != null) {
                    next.put(s);
                }
            }
            cfg.put("sources", next);
            DataPaths.write(CONFIG_FILE, cfg.toString());
            if (removed) {
                JSONObject idx = loadIndex();
                JSONArray tracks = arr(idx, "tracks");
                JSONArray kept = new JSONArray();
                for (int i = 0; i < tracks.length(); i++) {
                    JSONObject t = tracks.optJSONObject(i);
                    if (t != null && !id.equals(t.optString("sourceId", ""))) kept.put(t);
                }
                idx.put("tracks", kept);
                DataPaths.write(INDEX_FILE, idx.toString());
            }
            return err(removed ? "" : "source_not_found", removed ? "" : "来源不存在");
        }
    }

    // ------------------------------------------------------------ 扫描

    public static JSONObject scanAll() throws Exception {
        synchronized (SCAN_LOCK) {
            long started = System.currentTimeMillis();
            JSONObject cfg = loadConfig();
            JSONArray sources = arr(cfg, "sources");
            JSONArray tracks = new JSONArray();
            JSONObject perSource = new JSONObject();
            int errors = 0;
            for (int i = 0; i < sources.length(); i++) {
                JSONObject src = sources.optJSONObject(i);
                if (src == null) continue;
                String sid = src.optString("id", "");
                String name = src.optString("name", "");
                File root = new File(src.optString("path", ""));
                JSONObject stat = new JSONObject();
                stat.put("name", name);
                stat.put("path", root.getAbsolutePath());
                if (!root.isDirectory()) {
                    stat.put("ok", false);
                    stat.put("error", "目录不可访问");
                    errors++;
                    perSource.put(sid, stat);
                    continue;
                }
                List<File> files = new ArrayList<>();
                collectFiles(root, files, 0);
                Map<String, File> lyricByStem = new HashMap<>();
                for (File f : files) {
                    if (LYRIC_EXT.contains(extOf(f.getName()))) {
                        lyricByStem.put(relPath(root, f).replaceFirst("\\.[^./]+$", "").toLowerCase(Locale.ROOT), f);
                    }
                }
                int count = 0;
                int audio = 0;
                int video = 0;
                for (File f : files) {
                    String ext = extOf(f.getName());
                    boolean isAudio = AUDIO_EXT.contains(ext);
                    boolean isVideo = VIDEO_EXT.contains(ext);
                    if (!isAudio && !isVideo) continue;
                    try {
                        JSONObject t = buildTrack(src, root, f, isVideo ? "mv" : "audio");
                        String relStem = relPath(root, f).replaceFirst("\\.[^./]+$", "").toLowerCase(Locale.ROOT);
                        File lyr = lyricByStem.get(relStem);
                        if (lyr != null) {
                            t.put("lyricRelPath", relPath(root, lyr));
                            t.put("hasLyrics", true);
                        }
                        tracks.put(t);
                        count++;
                        if (isVideo) video++;
                        else audio++;
                    } catch (Exception e) {
                        errors++;
                        System.out.println("[music] scan skip " + f + ": " + e.getMessage());
                        MusicLog.warn("music", "scan skip " + f.getName() + ": " + e.getMessage());
                    }
                }
                stat.put("ok", true);
                stat.put("tracks", count);
                stat.put("audio", audio);
                stat.put("video", video);
                perSource.put(sid, stat);
            }
            pairVocals(tracks);
            JSONObject idx = new JSONObject();
            idx.put("version", 1);
            idx.put("scannedAt", System.currentTimeMillis());
            idx.put("tracks", tracks);
            DataPaths.write(INDEX_FILE, idx.toString());
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("tracks", tracks.length());
            out.put("errors", errors);
            out.put("elapsedMs", System.currentTimeMillis() - started);
            out.put("sources", perSource);
            System.out.println("[music] scan done tracks=" + tracks.length() + " errors=" + errors
                    + " ms=" + (System.currentTimeMillis() - started));
            return out;
        }
    }

    private static void collectFiles(File dir, List<File> out, int depth) throws Exception {
        if (out.size() >= 20000 || depth > 8) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                collectFiles(f, out, depth + 1);
            } else if (f.isFile()) {
                out.add(f);
            }
        }
    }

    private static String relPath(File root, File f) throws Exception {
        try {
            String r = root.getCanonicalPath();
            String p = f.getCanonicalPath();
            if (p.startsWith(r)) {
                String rel = p.substring(r.length());
                while (rel.startsWith(File.separator)) rel = rel.substring(File.separator.length());
                return rel.replace(File.separatorChar, '/');
            }
        } catch (Exception ignored) {
        }
        return f.getName();
    }

    private static JSONObject buildTrack(JSONObject src, File root, File f, String kind) throws Exception {
        String rel = relPath(root, f);
        String sid = src.optString("id", "");
        String id = "tr-" + sha1(sid + "|" + rel).substring(0, 14);
        String stem = stemOf(f.getName());
        String variant = "original";
        String clean = stem.replaceAll("[\\[（(【]?\\s*(伴奏|伴唱|纯音乐|instrumental|accompaniment)\\s*[\\]）)】]?", "").trim();
        if (!clean.equals(stem)) variant = "accompaniment";
        if (clean.isEmpty()) clean = stem;
        String title;
        String artist;
        String[] parts = clean.split("\\s+-\\s+");
        if (parts.length >= 2) {
            artist = parts[0].trim();
            title = parts[1].trim();
            if (title.isEmpty()) title = clean;
        } else {
            artist = "";
            title = clean;
        }
        JSONObject t = new JSONObject();
        t.put("id", id);
        t.put("title", title);
        JSONArray artists = new JSONArray();
        if (!artist.isEmpty()) artists.put(artist);
        t.put("artists", artists);
        t.put("album", "");
        t.put("sourceId", sid);
        t.put("sourceName", src.optString("name", ""));
        t.put("relPath", rel);
        t.put("ext", extOf(f.getName()));
        t.put("size", f.length());
        t.put("mtime", f.lastModified());
        t.put("mediaKind", kind);
        t.put("vocalVariant", variant);
        t.put("streamUrl", "/api/music/stream?id=" + id);
        t.put("hasLyrics", false);
        JSONObject ktv = new JSONObject();
        ktv.put("mediaKind", kind);
        ktv.put("vocalMode", "mixed");
        t.put("ktv", ktv);
        return t;
    }

    private static String normKey(JSONObject t) throws Exception {
        String title = t.optString("title", "").toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}，。！？、]", "");
        JSONArray ar = t.optJSONArray("artists");
        String artist = ar != null && ar.length() > 0 ? ar.optString(0, "").toLowerCase(Locale.ROOT) : "";
        return t.optString("mediaKind", "audio") + "|" + artist + "|" + title;
    }

    private static void pairVocals(JSONArray tracks) throws Exception {
        Map<String, JSONObject> originals = new HashMap<>();
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject t = tracks.optJSONObject(i);
            if (t == null) continue;
            if (!"accompaniment".equals(t.optString("vocalVariant", ""))) {
                originals.put(normKey(t), t);
            }
        }
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject acc = tracks.optJSONObject(i);
            if (acc == null || !"accompaniment".equals(acc.optString("vocalVariant", ""))) continue;
            JSONObject orig = originals.get(normKey(acc));
            if (orig == null) continue;
            JSONObject ko = orig.optJSONObject("ktv");
            if (ko == null) ko = new JSONObject();
            ko.put("mediaKind", orig.optString("mediaKind", "audio"));
            ko.put("vocalMode", "separate");
            ko.put("originalId", orig.optString("id", ""));
            ko.put("accompanimentId", acc.optString("id", ""));
            ko.put("originalTitle", orig.optString("title", ""));
            orig.put("ktv", ko);
            JSONObject ka = acc.optJSONObject("ktv");
            if (ka == null) ka = new JSONObject();
            ka.put("mediaKind", acc.optString("mediaKind", "audio"));
            ka.put("vocalMode", "separate");
            ka.put("originalId", orig.optString("id", ""));
            ka.put("accompanimentId", acc.optString("id", ""));
            ka.put("originalTitle", orig.optString("title", ""));
            acc.put("ktv", ka);
        }
    }

    // ------------------------------------------------------------ 查询

    public static JSONObject listTracks(String q, String sourceId, String kind, int page, int pageSize) throws Exception {
        JSONObject idx = loadIndex();
        JSONArray all = arr(idx, "tracks");
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        String[] tokens = needle.isEmpty() ? new String[0] : needle.split("\\s+");
        List<JSONObject> hit = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject t = all.optJSONObject(i);
            if (t == null) continue;
            if (sourceId != null && !sourceId.isEmpty() && !sourceId.equals(t.optString("sourceId", ""))) continue;
            if ("ktv".equals(kind)) {
                // KTV 歌本默认给可演唱的音频与 MV；本地曲库都可用
            } else if ("audio".equals(kind) || "mv".equals(kind)) {
                if (!kind.equals(t.optString("mediaKind", "audio"))) continue;
            }
            if (tokens.length > 0) {
                StringBuilder hay = new StringBuilder();
                hay.append(t.optString("title", "")).append(' ').append(t.optString("sourceName", ""));
                JSONArray ar = t.optJSONArray("artists");
                if (ar != null) for (int j = 0; j < ar.length(); j++) hay.append(' ').append(ar.optString(j, ""));
                String hayL = hay.toString().toLowerCase(Locale.ROOT);
                boolean ok = true;
                for (String tok : tokens) if (hayL.indexOf(tok) < 0) {
                    ok = false;
                    break;
                }
                if (!ok) continue;
            }
            hit.add(t);
        }
        Collections.sort(hit, new Comparator<JSONObject>() {
            public int compare(JSONObject a, JSONObject b) {
                int c = a.optString("title", "").compareToIgnoreCase(b.optString("title", ""));
                return c != 0 ? c : a.optString("id", "").compareTo(b.optString("id", ""));
            }
        });
        int ps = Math.max(1, Math.min(200, pageSize <= 0 ? 60 : pageSize));
        int pg = Math.max(1, page);
        int from = Math.min(hit.size(), (pg - 1) * ps);
        int to = Math.min(hit.size(), from + ps);
        JSONArray items = new JSONArray();
        for (int i = from; i < to; i++) items.put(publicTrack(hit.get(i)));
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("items", items);
        out.put("total", hit.size());
        out.put("page", pg);
        out.put("pageSize", ps);
        JSONObject idxInfo = loadIndex();
        out.put("scannedAt", idxInfo.optLong("scannedAt", 0));
        return out;
    }

    public static JSONObject publicTrack(JSONObject t) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", t.optString("id", ""));
        o.put("title", t.optString("title", ""));
        o.put("artists", t.optJSONArray("artists") == null ? new JSONArray() : t.optJSONArray("artists"));
        o.put("album", t.optString("album", ""));
        o.put("sourceId", t.optString("sourceId", ""));
        o.put("sourceName", t.optString("sourceName", ""));
        o.put("relPath", t.optString("relPath", ""));
        o.put("ext", t.optString("ext", ""));
        o.put("size", t.optLong("size", 0));
        o.put("mediaKind", t.optString("mediaKind", "audio"));
        o.put("vocalVariant", t.optString("vocalVariant", "original"));
        o.put("streamUrl", t.optString("streamUrl", "/api/music/stream?id=" + t.optString("id", "")));
        o.put("hasLyrics", t.optBoolean("hasLyrics", false));
        JSONObject k = t.optJSONObject("ktv");
        if (k != null) o.put("ktv", k);
        return o;
    }

    public static JSONObject findTrack(String id) throws Exception {
        if (id == null || id.isEmpty()) return null;
        JSONArray all = arr(loadIndex(), "tracks");
        for (int i = 0; i < all.length(); i++) {
            JSONObject t = all.optJSONObject(i);
            if (t != null && id.equals(t.optString("id", ""))) return t;
        }
        return null;
    }

    public static File resolveTrackFile(JSONObject track) throws Exception {
        if (track == null) return null;
        String sid = track.optString("sourceId", "");
        String rel = track.optString("relPath", "");
        JSONObject src = findSource(sid);
        if (src == null || rel.isEmpty()) return null;
        try {
            File root = new File(src.optString("path", ""));
            File f = new File(root, rel.replace('/', File.separatorChar));
            String rootCanon = root.getCanonicalPath();
            String fileCanon = f.getCanonicalPath();
            if (!fileCanon.startsWith(rootCanon + File.separator) && !fileCanon.equals(rootCanon)) return null;
            return f.isFile() ? f : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject findSource(String id) throws Exception {
        JSONArray sources = sourcesOut();
        for (int i = 0; i < sources.length(); i++) {
            JSONObject s = sources.optJSONObject(i);
            if (s != null && id.equals(s.optString("id", ""))) return s;
        }
        return null;
    }

    public static File resolveTrackLyricFile(JSONObject track) throws Exception {
        if (track == null) return null;
        String rel = track.optString("lyricRelPath", "");
        if (rel.isEmpty()) return null;
        JSONObject src = findSource(track.optString("sourceId", ""));
        if (src == null) return null;
        try {
            File root = new File(src.optString("path", ""));
            File f = new File(root, rel.replace('/', File.separatorChar));
            String rootCanon = root.getCanonicalPath();
            String fileCanon = f.getCanonicalPath();
            if (!fileCanon.startsWith(rootCanon + File.separator)) return null;
            return f.isFile() ? f : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------ 收藏 / 历史 / 歌单

    public static JSONObject toggleFavorite(String trackId, boolean add) throws Exception {
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray fav = arr(state, "favorites");
            JSONArray next = new JSONArray();
            boolean found = false;
            for (int i = 0; i < fav.length(); i++) {
                String id = fav.optString(i, "");
                if (trackId.equals(id)) {
                    found = true;
                    if (!add) continue;
                }
                if (!id.isEmpty()) next.put(id);
            }
            if (add && !found) next.put(trackId);
            state.put("favorites", next);
            saveState(state);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("favorites", next);
            return out;
        }
    }

    public static JSONObject addHistory(String trackId, long posMs) throws Exception {
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray hist = arr(state, "history");
            JSONArray next = new JSONArray();
            JSONObject item = new JSONObject();
            item.put("trackId", trackId);
            item.put("posMs", Math.max(0, posMs));
            item.put("at", System.currentTimeMillis());
            next.put(item);
            for (int i = 0; i < hist.length() && next.length() < 200; i++) {
                JSONObject o = hist.optJSONObject(i);
                if (o == null) continue;
                if (trackId.equals(o.optString("trackId", ""))) continue;
                next.put(o);
            }
            state.put("history", next);
            saveState(state);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("items", next);
            return out;
        }
    }

    public static JSONObject playlists(JSONObject body) throws Exception {
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray pls = arr(state, "playlists");
            String action = jsonStr(body, "action", "list");
            if ("create".equals(action)) {
                String name = jsonStr(body, "name", "新建歌单");
                JSONObject pl = new JSONObject();
                pl.put("id", randomId("pl-"));
                pl.put("name", name);
                pl.put("trackIds", new JSONArray());
                pl.put("createdAt", System.currentTimeMillis());
                pls.put(pl);
                saveState(state);
                return ok("playlists", pls);
            }
            if ("import".equals(action)) {
                JSONObject r = MusicPlaylistImport.fetch(jsonStr(body, "url", ""), jsonStr(body, "platform", ""));
                if (!r.optBoolean("ok", false)) return r;
                JSONArray items = r.optJSONArray("items");
                if (items == null) items = new JSONArray();
                JSONArray ids = new JSONArray();
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    String tid = it.optString("id", "");
                    if (!tid.isEmpty()) ids.put(tid);
                }
                JSONObject pl = new JSONObject();
                pl.put("id", randomId("pl-"));
                pl.put("name", r.optString("name", "导入的歌单"));
                pl.put("trackIds", ids);
                pl.put("onlineTracks", items);
                pl.put("source", r.optString("platform", ""));
                pl.put("externalId", r.optString("externalId", ""));
                if (!r.optString("coverUrl", "").isEmpty()) pl.put("coverUrl", r.optString("coverUrl", ""));
                if (!r.optString("sourceUrl", "").isEmpty()) pl.put("sourceUrl", r.optString("sourceUrl", ""));
                pl.put("createdAt", System.currentTimeMillis());
                pls.put(pl);
                saveState(state);
                JSONObject out = ok("playlist", pl);
                out.put("playlists", pls);
                out.put("imported", items.length());
                out.put("truncated", r.optBoolean("truncated", false));
                return out;
            }
            if ("delete".equals(action)) {
                String id = jsonStr(body, "id", "");
                JSONArray next = new JSONArray();
                for (int i = 0; i < pls.length(); i++) {
                    JSONObject p = pls.optJSONObject(i);
                    if (p != null && !id.equals(p.optString("id", ""))) next.put(p);
                }
                state.put("playlists", next);
                saveState(state);
                return ok("playlists", next);
            }
            if ("add".equals(action) || "remove".equals(action)) {
                String id = jsonStr(body, "id", "");
                String trackId = jsonStr(body, "trackId", "");
                for (int i = 0; i < pls.length(); i++) {
                    JSONObject p = pls.optJSONObject(i);
                    if (p == null || !id.equals(p.optString("id", ""))) continue;
                    JSONArray ids = p.optJSONArray("trackIds");
                    if (ids == null) ids = new JSONArray();
                    JSONArray next = new JSONArray();
                    boolean exists = false;
                    for (int j = 0; j < ids.length(); j++) {
                        String tid = ids.optString(j, "");
                        if (tid.equals(trackId)) exists = true;
                        if ("remove".equals(action) && tid.equals(trackId)) continue;
                        if (!tid.isEmpty()) next.put(tid);
                    }
                    if ("add".equals(action) && !exists && !trackId.isEmpty()) next.put(trackId);
                    p.put("trackIds", next);
                    // 在线曲目无法从本地曲库按 ID 解析，把完整元数据随歌单一起保存。
                    // 旧歌单没有 onlineTracks 字段，按需创建即可。
                    JSONObject track = body.optJSONObject("track");
                    JSONArray oldOnline = p.optJSONArray("onlineTracks");
                    if (track != null || oldOnline != null) {
                        JSONArray nextOnline = new JSONArray();
                        boolean replaced = false;
                        if (oldOnline != null) {
                            for (int j = 0; j < oldOnline.length(); j++) {
                                JSONObject o = oldOnline.optJSONObject(j);
                                if (o == null) continue;
                                String oid = o.optString("id", "");
                                if (oid.equals(trackId)) {
                                    if ("remove".equals(action)) continue;
                                    if (track == null) {
                                        nextOnline.put(o);
                                    } else {
                                        nextOnline.put(track);
                                    }
                                    replaced = true;
                                    continue;
                                }
                                nextOnline.put(o);
                            }
                        }
                        if ("add".equals(action) && track != null && !replaced && track.optBoolean("online", false)
                                && trackId.equals(track.optString("id", ""))) {
                            nextOnline.put(track);
                        }
                        if (nextOnline.length() > 0 || "remove".equals(action)) p.put("onlineTracks", nextOnline);
                    }
                    saveState(state);
                    return ok("playlist", p);
                }
                return err("playlist_not_found", "歌单不存在");
            }
            return ok("playlists", pls);
        }
    }

    /**
     * 把已绑定账号同步到的远端歌单写入本地：同一平台 + 同一 externalId 视为同一个歌单，
     * 再次同步时覆盖曲目（保留本地歌单 id/创建时间），否则新建一个歌单。
     */
    public static JSONObject upsertRemotePlaylist(JSONObject detail) throws Exception {
        String platform = jsonStr(detail, "platform", "");
        String externalId = jsonStr(detail, "externalId", "");
        String name = jsonStr(detail, "name", "同步的歌单");
        JSONArray items = detail.optJSONArray("items");
        if (items == null) items = new JSONArray();
        JSONArray ids = new JSONArray();
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            String tid = it.optString("id", "");
            if (!tid.isEmpty()) ids.put(tid);
        }
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray pls = arr(state, "playlists");
            JSONObject found = null;
            for (int i = 0; i < pls.length(); i++) {
                JSONObject p = pls.optJSONObject(i);
                if (p == null) continue;
                if (platform.equals(p.optString("source", "")) && externalId.equals(p.optString("externalId", ""))) {
                    found = p;
                    break;
                }
            }
            boolean created = false;
            if (found == null) {
                found = new JSONObject();
                found.put("id", randomId("pl-"));
                found.put("createdAt", System.currentTimeMillis());
                pls.put(found);
                created = true;
            }
            found.put("name", name);
            found.put("trackIds", ids);
            found.put("onlineTracks", items);
            found.put("source", platform);
            found.put("externalId", externalId);
            found.put("coverUrl", jsonStr(detail, "coverUrl", ""));
            found.put("sourceUrl", jsonStr(detail, "sourceUrl", ""));
            found.put("syncedAt", System.currentTimeMillis());
            found.put("remoteTotal", detail.optInt("total", items.length()));
            found.put("truncated", detail.optBoolean("truncated", false));
            state.put("playlists", pls);
            saveState(state);
            JSONObject out = ok("playlist", found);
            out.put("playlists", pls);
            out.put("created", created);
            out.put("imported", items.length());
            out.put("truncated", detail.optBoolean("truncated", false));
            return out;
        }
    }

    // ------------------------------------------------------------ 歌词缓存

    public static File lyricCacheFile(String trackId) throws Exception {
        return DataPaths.dir(LYRIC_DIR).resolve(trackId + ".lrc").toFile();
    }

    public static void saveLyricCache(String trackId, String text) throws Exception {
        if (trackId == null || trackId.isEmpty() || text == null) return;
        try {
            Files.write(lyricCacheFile(trackId).toPath(), text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            System.out.println("[music] lyric cache write failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 下载

    public static JSONObject startDownload(JSONObject body) throws Exception {
        String url = jsonStr(body, "url", "");
        if (url.isEmpty()) return err("miss_url", "缺少下载地址");
        String title = jsonStr(body, "title", "在线歌曲");
        String artist = jsonStr(body, "artist", "");
        String id = "dl-" + DOWNLOAD_SEQ.incrementAndGet() + "-" + System.currentTimeMillis();
        String ext = jsonStr(body, "ext", "mp3").replaceAll("[^a-zA-Z0-9]", "");
        if (ext.isEmpty()) ext = "mp3";
        File dir = DataPaths.dir(DOWNLOAD_DIR).toFile();
        File out = new File(dir, id + "." + ext);
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray downloads = arr(state, "downloads");
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("title", title);
            item.put("artist", artist);
            item.put("url", url);
            item.put("file", out.getName());
            item.put("status", "running");
            item.put("received", 0);
            item.put("total", 0);
            item.put("createdAt", System.currentTimeMillis());
            downloads.put(item);
            state.put("downloads", trimDownloads(downloads));
            saveState(state);
            final String fid = id;
            final String fTitle = title;
            MusicLog.info("music", "download start id=" + fid + " title=" + fTitle);
            Thread th = new Thread(() -> {
                try {
                    runDownload(fid, url, out);
                } catch (Exception e) {
                    System.out.println("[music] download thread failed: " + e.getMessage());
                    MusicLog.error("music", "download thread failed id=" + fid + ": " + e.getMessage());
                }
            }, "meow-music-dl-" + fid);
            th.setDaemon(true);
            th.start();
            return ok("item", item);
        }
    }

    private static JSONArray trimDownloads(JSONArray arr) throws Exception {
        // keep newest 100
        while (arr.length() > 100) arr.remove(0);
        return arr;
    }

    private static void runDownload(String id, String url, File out) throws Exception {
        HttpURLConnection c = null;
        InputStream in = null;
        OutputStream os = null;
        try {
            c = (HttpURLConnection) Outbound.open(new URL(url));
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 MeowMusic/1.0");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new java.io.IOException("HTTP " + code);
            long total = c.getContentLengthLong();
            in = c.getInputStream();
            os = new FileOutputStream(out);
            byte[] buf = new byte[16 * 1024];
            long got = 0;
            int n;
            long last = 0;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                got += n;
                if (System.currentTimeMillis() - last > 400) {
                    last = System.currentTimeMillis();
                    updateDownload(id, "running", got, total, "");
                }
            }
            os.flush();
            updateDownload(id, "done", got, total, "");
            MusicLog.count("music.download", true);
            MusicLog.info("music", "download done id=" + id + " bytes=" + got);
        } catch (Exception e) {
            try {
                if (out.exists()) out.delete();
            } catch (Exception ignored) {
            }
            updateDownload(id, "failed", 0, 0, String.valueOf(e.getMessage()));
            MusicLog.count("music.download", false);
            MusicLog.warn("music", "download failed id=" + id + ": " + e.getMessage());
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            try {
                if (os != null) os.close();
            } catch (Exception ignored) {
            }
            if (c != null) c.disconnect();
        }
    }

    private static void updateDownload(String id, String status, long received, long total, String error) throws Exception {
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray arr = arr(state, "downloads");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !id.equals(o.optString("id", ""))) continue;
                o.put("status", status);
                o.put("received", received);
                o.put("total", total);
                if (!error.isEmpty()) o.put("error", error);
            }
            saveState(state);
        }
    }

    public static JSONObject downloadsList() throws Exception {
        JSONObject state = loadState();
        JSONArray arr = state.optJSONArray("downloads");
        if (arr == null) arr = new JSONArray();
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("items", arr);
        return out;
    }

    public static JSONObject deleteDownload(String id) throws Exception {
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray arr = arr(state, "downloads");
            JSONArray next = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (id.equals(o.optString("id", ""))) {
                    try {
                        File f = new File(DataPaths.dir(DOWNLOAD_DIR).toFile(), o.optString("file", ""));
                        if (f.isFile()) f.delete();
                    } catch (Exception ignored) {
                    }
                    continue;
                }
                next.put(o);
            }
            state.put("downloads", next);
            saveState(state);
            return ok("downloads", next);
        }
    }

    public static File resolveDownloadFile(String id) throws Exception {
        JSONArray arr = loadState().optJSONArray("downloads");
        if (arr == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null || !id.equals(o.optString("id", ""))) continue;
            File f = new File(DataPaths.dir(DOWNLOAD_DIR).toFile(), o.optString("file", ""));
            return f.isFile() ? f : null;
        }
        return null;
    }

    // ------------------------------------------------------------ LX 源配置

    public static JSONArray lxSourcesOut() throws Exception {
        JSONArray arr = loadLx().optJSONArray("sources");
        JSONArray out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) continue;
            JSONObject o = sourcePublic(s);
            o.put("priority", i);
            out.put(o);
        }
        return out;
    }

    public static JSONArray enabledLxSources() throws Exception {
        JSONArray arr = loadLx().optJSONArray("sources");
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s != null && s.optBoolean("enabled", true)) out.put(s);
        }
        return out;
    }

    public static JSONObject saveLxSource(JSONObject body) throws Exception {
        String name = jsonStr(body, "name", "");
        String script = body.optString("script", "");
        if (script.trim().isEmpty()) return err("miss_script", "请粘贴 LX 源脚本内容");
        if (name.isEmpty()) name = "LX 源";
        String id = "lx-" + sha1(name + ":" + script).substring(0, 10);
        String sourceUrl = jsonStr(body, "sourceUrl", "");
        synchronized (LOCK) {
            JSONObject root = loadLx();
            JSONArray arr = arr(root, "sources");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s != null && id.equals(s.optString("id", ""))) {
                    s.put("script", script);
                    s.put("name", name);
                    s.put("enabled", true);
                    s.put("status", "saved");
                    if (!sourceUrl.isEmpty()) s.put("sourceUrl", sourceUrl);
                    s.put("lastTestAt", 0);
                    s.remove("lastError");
                    saveLx(root);
                    return ok("source", sourcePublic(s));
                }
            }
            JSONObject s = new JSONObject();
            s.put("id", id);
            s.put("name", name);
            s.put("script", script);
            if (!sourceUrl.isEmpty()) s.put("sourceUrl", sourceUrl);
            s.put("enabled", true);
            s.put("status", "saved");
            s.put("platforms", new JSONArray());
            s.put("addedAt", System.currentTimeMillis());
            arr.put(s);
            root.put("sources", arr);
            saveLx(root);
            return ok("source", sourcePublic(s));
        }
    }

    private static JSONObject sourcePublic(JSONObject s) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", s.optString("id", ""));
        o.put("name", s.optString("name", ""));
        o.put("enabled", s.optBoolean("enabled", true));
        o.put("platforms", s.optJSONArray("platforms") == null ? new JSONArray() : s.optJSONArray("platforms"));
        o.put("status", s.optString("status", "unknown"));
        o.put("scriptLength", s.optString("script", "").length());
        o.put("addedAt", s.optLong("addedAt", 0));
        o.put("lastTestAt", s.optLong("lastTestAt", 0));
        if (s.has("lastError")) o.put("lastError", s.optString("lastError", ""));
        if (s.has("sourceUrl")) o.put("sourceUrl", s.optString("sourceUrl", ""));
        return o;
    }

    public static JSONObject deleteLxSource(String id) throws Exception {
        synchronized (LOCK) {
            JSONObject root = loadLx();
            JSONArray arr = arr(root, "sources");
            JSONArray next = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s != null && !id.equals(s.optString("id", ""))) next.put(s);
            }
            root.put("sources", next);
            saveLx(root);
            return ok("sources", lxSourcesOut());
        }
    }

    public static JSONObject lxSourceRaw(String id) throws Exception {
        JSONArray arr = loadLx().optJSONArray("sources");
        if (arr == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s != null && s.optBoolean("enabled", true) && id.equals(s.optString("id", ""))) return s;
        }
        return null;
    }

    public static JSONObject firstLxSource() throws Exception {
        JSONArray arr = loadLx().optJSONArray("sources");
        if (arr == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s != null && s.optBoolean("enabled", true)) return s;
        }
        return null;
    }

    /** 按 id 取源；{@code includeDisabled=true} 用于测试/编辑，不影响解析路径。 */
    public static JSONObject lxSourceById(String id, boolean includeDisabled) throws Exception {
        JSONArray arr = loadLx().optJSONArray("sources");
        if (arr == null || id == null || id.isEmpty()) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null || !id.equals(s.optString("id", ""))) continue;
            if (!includeDisabled && !s.optBoolean("enabled", true)) return null;
            return s;
        }
        return null;
    }

    /** 启用/停用、上下移动。顺序即多源回退优先级。 */
    public static JSONObject updateLxSource(JSONObject body) throws Exception {
        String action = jsonStr(body, "action", "");
        String id = jsonStr(body, "id", "");
        synchronized (LOCK) {
            JSONObject root = loadLx();
            JSONArray arr = arr(root, "sources");
            int idx = -1;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s != null && id.equals(s.optString("id", ""))) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) return err("lx_source_missing", "洛雪源不存在");
            JSONObject s = arr.optJSONObject(idx);
            if ("toggle".equals(action)) {
                s.put("enabled", body.has("enabled") ? body.optBoolean("enabled", true) : !s.optBoolean("enabled", true));
            } else if ("move".equals(action)) {
                int dir = body.optInt("direction", 0);
                if (dir == 0) dir = "up".equals(jsonStr(body, "directionText", "")) ? -1 : 1;
                int target = Math.max(0, Math.min(arr.length() - 1, idx + (dir < 0 ? -1 : 1)));
                if (target != idx) {
                    JSONArray next = new JSONArray();
                    for (int i = 0; i < arr.length(); i++) {
                        if (i == idx) continue;
                        next.put(arr.opt(i));
                    }
                    // 插入到目标位置
                    JSONArray ordered = new JSONArray();
                    for (int i = 0; i < next.length(); i++) {
                        if (i == target) ordered.put(s);
                        ordered.put(next.opt(i));
                    }
                    if (target >= next.length()) ordered.put(s);
                    arr = ordered;
                }
            } else if ("rename".equals(action)) {
                String name = jsonStr(body, "name", "").trim();
                if (!name.isEmpty()) s.put("name", name);
            } else {
                return err("bad_action", "未知洛雪源操作");
            }
            root.put("sources", arr);
            saveLx(root);
            JSONObject out = ok("sources", lxSourcesOut());
            out.put("source", sourcePublic(s));
            return out;
        }
    }

    public static void updateLxSourceStatus(String id, boolean enabled, JSONArray platforms, String status) throws Exception {
        updateLxSourceStatus(id, enabled, platforms, status, "");
    }

    public static void updateLxSourceStatus(String id, boolean enabled, JSONArray platforms, String status, String error) throws Exception {
        synchronized (LOCK) {
            JSONObject root = loadLx();
            JSONArray arr = arr(root, "sources");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s == null || !id.equals(s.optString("id", ""))) continue;
                s.put("enabled", enabled);
                if (platforms != null) s.put("platforms", platforms);
                if (status != null) s.put("status", status);
                s.put("lastTestAt", System.currentTimeMillis());
                if (error == null || error.isEmpty()) s.remove("lastError");
                else s.put("lastError", error.length() > 300 ? error.substring(0, 300) : error);
            }
            saveLx(root);
        }
    }

    // ------------------------------------------------------------ 响应小工具

    public static JSONObject ok(String key, Object value) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ok", true);
        if (key != null) o.put(key, value);
        return o;
    }

    public static JSONObject err(String code, String msg) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ok", false);
        o.put("code", code == null ? "error" : code);
        o.put("msg", msg == null ? "" : msg);
        return o;
    }
}