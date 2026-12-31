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
import java.net.URLEncoder;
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
    private static final java.util.concurrent.ConcurrentHashMap<String, HttpURLConnection> DL_CONN = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<String> DL_PAUSED = Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static final Set<String> DL_CANCELED = Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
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
        JSONArray src = cfg.optJSONArray("sources");
        for (int i = 0; i < src.length(); i++) {
            JSONObject s = src.optJSONObject(i);
            if (s == null) continue;
            if (!s.has("type")) s.put("type", "local");
            if ("library".equals(s.optString("type", ""))) {
                JSONObject lib = Library.findLib(s.optString("libId", ""));
                s.put("available", lib != null);
                if (lib != null) {
                    s.put("libType", lib.optString("type", "webdav"));
                    s.put("libName", lib.optString("name", ""));
                }
            } else {
                s.put("available", new File(s.optString("path", "")).isDirectory());
            }
        }
        return src;
    }

    /** 影视片库列表（音乐来源复用同一套本地/网盘/WebDAV/SMB/Alist 配置）。 */
    public static JSONObject libraryLibs() throws Exception {
        JSONArray libs = Library.publicConfig();
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("libs", libs);
        return out;
    }

    private static String normalizeRel(String rel) throws Exception {
        String r = rel == null ? "" : rel.trim().replace('\\', '/');
        while (r.startsWith("/")) r = r.substring(1);
        while (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        while (r.contains("//")) r = r.replace("//", "/");
        if (!r.isEmpty()) {
            for (String seg : r.split("/")) {
                if ("..".equals(seg)) throw new IllegalArgumentException("路径不能包含 ..");
            }
        }
        return r;
    }

    public static JSONObject addSource(JSONObject body) throws Exception {
        String libId = jsonStr(body, "libraryId", "");
        if (!libId.isEmpty()) {
            JSONObject lib = Library.findLib(libId);
            if (lib == null) return err("lib_not_found", "片库不存在，请先在「影视片库」或下方新建片库");
            String rel;
            try {
                rel = normalizeRel(jsonStr(body, "path", ""));
                Library.browse(lib, rel);
            } catch (Exception e) {
                return err("browse_failed", "无法读取片库目录：" + Library.explain(e));
            }
            synchronized (LOCK) {
                JSONObject cfg = loadConfig();
                JSONArray sources = arr(cfg, "sources");
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject s = sources.optJSONObject(i);
                    if (s != null && "library".equals(s.optString("type", ""))
                            && libId.equals(s.optString("libId", "")) && rel.equals(s.optString("path", ""))) {
                        return ok("source", s);
                    }
                }
                String libName = lib.optString("name", "片库");
                String defName = libName;
                if (!rel.isEmpty()) {
                    int slash = rel.lastIndexOf('/');
                    defName = libName + " / " + (slash >= 0 ? rel.substring(slash + 1) : rel);
                }
                String name = jsonStr(body, "name", defName);
                String id = "ms-" + sha1("lib:" + libId + ":" + rel).substring(0, 10);
                JSONObject src = new JSONObject();
                src.put("id", id);
                src.put("name", name);
                src.put("type", "library");
                src.put("libId", libId);
                src.put("path", rel);
                src.put("libType", lib.optString("type", "webdav"));
                src.put("libName", libName);
                src.put("addedAt", System.currentTimeMillis());
                sources.put(src);
                cfg.put("sources", sources);
                DataPaths.write(CONFIG_FILE, cfg.toString());
                return ok("source", src);
            }
        }
        String rawPath = jsonStr(body, "path", "");
        if (rawPath.isEmpty()) return err("miss_path", "请选择片库目录或填写音乐目录");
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
                if ("library".equals(src.optString("type", ""))) {
                    errors += scanLibrarySource(src, tracks, perSource);
                    continue;
                }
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
                Map<String, File> coverByDir = new HashMap<>();
                for (File f : files) {
                    String fn = f.getName().toLowerCase(Locale.ROOT);
                    if (LYRIC_EXT.contains(extOf(f.getName()))) {
                        lyricByStem.put(relPath(root, f).replaceFirst("\\.[^./]+$", "").toLowerCase(Locale.ROOT), f);
                    } else if (fn.equals("cover.jpg") || fn.equals("cover.jpeg") || fn.equals("cover.png")
                            || fn.equals("folder.jpg") || fn.equals("folder.png") || fn.equals("album.jpg") || fn.equals("front.jpg")) {
                        String rel = relPath(root, f);
                        int slash = rel.lastIndexOf('/');
                        String dir = slash >= 0 ? rel.substring(0, slash) : "";
                        if (!coverByDir.containsKey(dir)) coverByDir.put(dir, f);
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
                        String relNow = relPath(root, f);
                        int slashNow = relNow.lastIndexOf('/');
                        File cover = coverByDir.get(slashNow >= 0 ? relNow.substring(0, slashNow) : "");
                        if (cover != null) {
                            t.put("coverRelPath", relPath(root, cover));
                            t.put("coverUrl", "/api/music/cover?id=" + t.optString("id", ""));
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

    /**
     * 扫描引用影视片库的音乐来源：复用 {@link Library#browse} 遍历本地/WebDAV/SMB/Alist/网盘目录。
     * 曲目的 relPath 相对音乐来源子目录，播放时再拼回片库相对路径。
     */
    private static int scanLibrarySource(JSONObject src, JSONArray tracks, JSONObject perSource) throws Exception {
        String sid = src.optString("id", "");
        JSONObject stat = new JSONObject();
        stat.put("name", src.optString("name", ""));
        stat.put("libId", src.optString("libId", ""));
        stat.put("path", src.optString("path", ""));
        JSONObject lib = Library.findLib(src.optString("libId", ""));
        if (lib == null) {
            stat.put("ok", false);
            stat.put("error", "片库不存在或已删除");
            perSource.put(sid, stat);
            return 1;
        }
        String baseRel = normalizeRel(src.optString("path", ""));
        List<String> files = new ArrayList<>();
        Map<String, String> lyricByStem = new HashMap<>();
        Map<String, String> coverByDir = new HashMap<>();
        int[] errors = new int[]{0};
        String[] coverNames = {"cover.jpg", "cover.jpeg", "cover.png", "folder.jpg", "folder.png", "album.jpg", "front.jpg"};
        walkLibrary(lib, baseRel, 0, files, lyricByStem, coverByDir, coverNames, new int[]{0}, errors);
        int count = 0, audio = 0, video = 0;
        for (String fullRel : files) {
            String fileName = fullRel.contains("/") ? fullRel.substring(fullRel.lastIndexOf('/') + 1) : fullRel;
            String ext = extOf(fileName);
            boolean isAudio = AUDIO_EXT.contains(ext);
            boolean isVideo = VIDEO_EXT.contains(ext);
            if (!isAudio && !isVideo) continue;
            try {
                String rel = fullRel;
                if (!baseRel.isEmpty()) {
                    if (fullRel.equals(baseRel)) rel = "";
                    else if (fullRel.startsWith(baseRel + "/")) rel = fullRel.substring(baseRel.length() + 1);
                }
                if (rel.isEmpty()) continue;
                int slash = rel.lastIndexOf('/');
                String dir = slash >= 0 ? rel.substring(0, slash) : "";
                int fs = fullRel.lastIndexOf('/');
                String fullDir = fs >= 0 ? fullRel.substring(0, fs) : "";
                String cover = coverByDir.get(fullDir);
                JSONObject t = buildTrackFromMeta(src, rel, fileName, 0L, 0L, isVideo ? "mv" : "audio");
                String stem = rel.replaceFirst("\\.[^./]+$", "").toLowerCase(Locale.ROOT);
                String lyr = lyricByStem.get(stem);
                if (lyr != null) {
                    String lrel = lyr;
                    if (!baseRel.isEmpty() && lyr.startsWith(baseRel + "/")) lrel = lyr.substring(baseRel.length() + 1);
                    t.put("lyricRelPath", lrel);
                    t.put("hasLyrics", true);
                }
                if (cover != null) {
                    String crel = cover;
                    if (!baseRel.isEmpty() && cover.startsWith(baseRel + "/")) crel = cover.substring(baseRel.length() + 1);
                    t.put("coverRelPath", crel);
                    t.put("coverUrl", "/api/music/cover?id=" + t.optString("id", ""));
                }
                t.put("dir", dir);
                tracks.put(t);
                count++;
                if (isVideo) video++;
                else audio++;
            } catch (Exception e) {
                errors[0]++;
                MusicLog.warn("music", "scan skip " + fileName + ": " + e.getMessage());
            }
        }
        stat.put("ok", true);
        stat.put("tracks", count);
        stat.put("audio", audio);
        stat.put("video", video);
        stat.put("libType", lib.optString("type", "webdav"));
        perSource.put(sid, stat);
        return errors[0];
    }

    private static void walkLibrary(JSONObject lib, String rel, int depth, List<String> files,
                                    Map<String, String> lyricByStem, Map<String, String> coverByDir,
                                    String[] coverNames, int[] visited, int[] errors) {
        if (depth > 8 || visited[0] >= 20000) return;
        visited[0]++;
        try {
            JSONObject page = Library.browse(lib, rel);
            JSONArray dirs = page.optJSONArray("dirs");
            JSONArray pageFiles = page.optJSONArray("files");
            String dirCover = null;
            if (pageFiles != null) {
                for (int i = 0; i < pageFiles.length(); i++) {
                    JSONObject f = pageFiles.optJSONObject(i);
                    if (f == null) continue;
                    String name = f.optString("name", "");
                    String nl = name.toLowerCase(Locale.ROOT);
                    for (String c : coverNames) {
                        if (dirCover == null && nl.equals(c)) {
                            dirCover = normalizeRel(f.optString("path", ""));
                        }
                    }
                    String path = normalizeRel(f.optString("path", ""));
                    if (path.isEmpty()) continue;
                    if (LYRIC_EXT.contains(extOf(name))) {
                        lyricByStem.put(path.replaceFirst("\\.[^./]+$", "").toLowerCase(Locale.ROOT), path);
                    } else if (AUDIO_EXT.contains(extOf(name)) || VIDEO_EXT.contains(extOf(name))) {
                        files.add(path);
                    }
                }
            }
            if (dirCover != null) coverByDir.put(rel, dirCover);
            if (dirs != null) {
                for (int i = 0; i < dirs.length(); i++) {
                    JSONObject d = dirs.optJSONObject(i);
                    if (d == null) continue;
                    String name = d.optString("name", "");
                    if (name.startsWith(".")) continue;
                    String dp = normalizeRel(d.optString("path", ""));
                    if (dp.isEmpty()) continue;
                    walkLibrary(lib, dp, depth + 1, files, lyricByStem, coverByDir, coverNames, visited, errors);
                    if (visited[0] >= 20000) break;
                }
            }
        } catch (Exception e) {
            errors[0]++;
            MusicLog.warn("music", "library browse failed rel=" + rel + ": " + e.getMessage());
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
        return buildTrackFromMeta(src, relPath(root, f), f.getName(), f.length(), f.lastModified(), kind);
    }

    private static JSONObject buildTrackFromMeta(JSONObject src, String rel, String fileName, long size, long mtime, String kind) throws Exception {
        String sid = src.optString("id", "");
        String id = "tr-" + sha1(sid + "|" + rel).substring(0, 14);
        String stem = stemOf(fileName);
        String variant = "original";
        String clean = stem.replaceAll("[\\[（(【]?\\s*(伴奏|伴唱|纯音乐|instrumental|accompaniment)\\s*[\\]）)】]?", "").trim();
        if (!clean.equals(stem)) variant = "accompaniment";
        if (clean.isEmpty()) clean = stem;
        String title;
        String artist;
        String album = "";
        String[] parts = clean.split("\\s+-\\s+");
        if (parts.length >= 2) {
            artist = parts[0].trim();
            title = parts[1].trim();
            if (title.isEmpty()) title = clean;
            if (parts.length >= 3 && album.isEmpty()) album = parts[2].trim();
        } else {
            artist = "";
            title = clean;
        }
        int slash = rel.lastIndexOf('/');
        String dir = slash >= 0 ? rel.substring(0, slash) : "";
        JSONObject t = new JSONObject();
        t.put("id", id);
        t.put("title", title);
        JSONArray artists = new JSONArray();
        if (!artist.isEmpty()) artists.put(artist);
        t.put("artists", artists);
        t.put("album", album);
        t.put("sourceId", sid);
        t.put("sourceName", src.optString("name", ""));
        t.put("relPath", rel);
        if (!dir.isEmpty()) t.put("dir", dir);
        t.put("ext", extOf(fileName));
        t.put("size", Math.max(0L, size));
        t.put("mtime", Math.max(0L, mtime));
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
        return listTracks(q, sourceId, kind, "", "", "", page, pageSize);
    }

    public static JSONObject listTracks(String q, String sourceId, String kind, String artist, String album,
                                        String sort, int page, int pageSize) throws Exception {
        JSONObject idx = loadIndex();
        JSONArray all = arr(idx, "tracks");
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        String[] tokens = needle.isEmpty() ? new String[0] : needle.split("\\s+");
        String wantArtist = artist == null ? "" : artist.trim();
        String wantAlbum = album == null ? "" : album.trim();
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
            if (!wantArtist.isEmpty()) {
                JSONArray ar0 = t.optJSONArray("artists");
                boolean has = false;
                if (ar0 != null) for (int j = 0; j < ar0.length(); j++) if (wantArtist.equals(ar0.optString(j, ""))) has = true;
                if (!has) continue;
            }
            if (!wantAlbum.isEmpty() && !wantAlbum.equals(t.optString("album", ""))) continue;
            if (tokens.length > 0) {
                StringBuilder hay = new StringBuilder();
                hay.append(t.optString("title", "")).append(' ').append(t.optString("sourceName", ""))
                        .append(' ').append(t.optString("album", "")).append(' ').append(t.optString("dir", ""));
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
        final String sortKey = sort == null ? "" : sort.trim().toLowerCase(Locale.ROOT);
        Collections.sort(hit, new Comparator<JSONObject>() {
            public int compare(JSONObject a, JSONObject b) {
                int c = 0;
                if ("artist".equals(sortKey)) {
                    c = firstArtist(a).compareToIgnoreCase(firstArtist(b));
                } else if ("album".equals(sortKey)) {
                    c = a.optString("album", "").compareToIgnoreCase(b.optString("album", ""));
                } else if ("duration".equals(sortKey)) {
                    c = Long.compare(a.optLong("durationMs", 0), b.optLong("durationMs", 0));
                } else if ("added".equals(sortKey) || "recent".equals(sortKey)) {
                    c = Long.compare(b.optLong("mtime", 0), a.optLong("mtime", 0));
                } else if ("source".equals(sortKey)) {
                    c = a.optString("sourceName", "").compareToIgnoreCase(b.optString("sourceName", ""));
                } else {
                    c = a.optString("title", "").compareToIgnoreCase(b.optString("title", ""));
                }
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

    private static String firstArtist(JSONObject t) {
        JSONArray ar = t.optJSONArray("artists");
        if (ar != null && ar.length() > 0) return ar.optString(0, "");
        return "";
    }

    /** 曲库歌手/专辑聚合视图。 */
    public static JSONObject groups(String by) throws Exception {
        String key = "album".equals(by) ? "album" : "artist";
        JSONArray all = arr(loadIndex(), "tracks");
        Map<String, JSONObject> map = new LinkedHashMap<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject t = all.optJSONObject(i);
            if (t == null) continue;
            int slash = t.optString("album", "").isEmpty() ? 0 : 0;
            List<String> names = new ArrayList<>();
            if ("album".equals(key)) {
                String al = t.optString("album", "").trim();
                names.add(al.isEmpty() ? "未知专辑" : al);
            } else {
                JSONArray ar = t.optJSONArray("artists");
                if (ar != null) for (int j = 0; j < ar.length(); j++) {
                    String a = ar.optString(j, "").trim();
                    if (!a.isEmpty()) names.add(a);
                }
                if (names.isEmpty()) names.add("未知歌手");
            }
            for (String name : names) {
                JSONObject g = map.get(name);
                if (g == null) {
                    g = new JSONObject();
                    g.put("name", name);
                    g.put("count", 0);
                    g.put("coverUrl", "");
                    map.put(name, g);
                }
                g.put("count", g.optInt("count", 0) + 1);
                if (g.optString("coverUrl", "").isEmpty() && !t.optString("coverUrl", "").isEmpty()) {
                    g.put("coverUrl", t.optString("coverUrl", ""));
                }
            }
        }
        List<JSONObject> list = new ArrayList<>(map.values());
        Collections.sort(list, new Comparator<JSONObject>() {
            public int compare(JSONObject a, JSONObject b) {
                int c = Integer.compare(b.optInt("count", 0), a.optInt("count", 0));
                return c != 0 ? c : a.optString("name", "").compareToIgnoreCase(b.optString("name", ""));
            }
        });
        JSONArray items = new JSONArray();
        for (JSONObject g : list) items.put(g);
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("by", key);
        out.put("groups", items);
        return out;
    }

    /** 曲库健康检查：缺失文件（能本地校验的来源）与重复曲目（同歌手+歌名，优先保留无损/较大文件）。 */
    public static JSONObject libraryHealth() throws Exception {
        JSONArray all = arr(loadIndex(), "tracks");
        JSONArray missing = new JSONArray();
        Map<String, List<JSONObject>> dupMap = new LinkedHashMap<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject t = all.optJSONObject(i);
            if (t == null) continue;
            JSONObject src = findSource(t.optString("sourceId", ""));
            if (src != null) {
                boolean canCheck = "local".equals(src.optString("type", "local"));
                if ("library".equals(src.optString("type", ""))) {
                    JSONObject lib = Library.findLib(src.optString("libId", ""));
                    canCheck = lib != null && "local".equals(lib.optString("type", ""));
                }
                if (canCheck) {
                    File f = resolveTrackFile(t);
                    if (f == null || !f.isFile()) missing.put(publicTrack(t));
                }
            }
            String key = normKey(t) + "|" + t.optString("vocalVariant", "original");
            List<JSONObject> l = dupMap.get(key);
            if (l == null) {
                l = new ArrayList<>();
                dupMap.put(key, l);
            }
            l.add(t);
        }
        JSONArray dups = new JSONArray();
        for (Map.Entry<String, List<JSONObject>> e : dupMap.entrySet()) {
            if (e.getValue().size() < 2) continue;
            List<JSONObject> l = e.getValue();
            Collections.sort(l, new Comparator<JSONObject>() {
                public int compare(JSONObject a, JSONObject b) {
                    int c = Integer.compare(sizeOf(b), sizeOf(a));
                    if (c != 0) return c;
                    return a.optString("id", "").compareTo(b.optString("id", ""));
                }
            });
            JSONObject group = new JSONObject();
            group.put("key", e.getKey());
            JSONArray items = new JSONArray();
            for (int j = 0; j < l.size(); j++) items.put(publicTrack(l.get(j)));
            group.put("items", items);
            dups.put(group);
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("missing", missing);
        out.put("duplicates", dups);
        out.put("trackCount", all.length());
        return out;
    }

    private static int sizeOf(JSONObject t) {
        long s = t.optLong("size", 0);
        return s > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) s;
    }

    /** 清理缺失或重复曲目；重复项保留每组第一项（健康检查已按文件大小/无损优先排序）。 */
    public static JSONObject cleanupLibrary(JSONObject body) throws Exception {
        String action = jsonStr(body, "action", "");
        synchronized (LOCK) {
            JSONObject idx = loadIndex();
            JSONArray all = arr(idx, "tracks");
            Set<String> remove = new HashSet<>();
            if ("remove_missing".equals(action)) {
                JSONObject health = libraryHealth();
                JSONArray miss = health.optJSONArray("missing");
                if (miss != null) for (int i = 0; i < miss.length(); i++) {
                    JSONObject t = miss.optJSONObject(i);
                    if (t != null) remove.add(t.optString("id", ""));
                }
            } else if ("remove_duplicates".equals(action)) {
                JSONObject health = libraryHealth();
                JSONArray dups = health.optJSONArray("duplicates");
                if (dups != null) for (int i = 0; i < dups.length(); i++) {
                    JSONObject g = dups.optJSONObject(i);
                    JSONArray items = g == null ? null : g.optJSONArray("items");
                    if (items == null) continue;
                    for (int j = 1; j < items.length(); j++) {
                        JSONObject t = items.optJSONObject(j);
                        if (t != null) remove.add(t.optString("id", ""));
                    }
                }
            } else {
                return err("bad_action", "不支持的清理操作");
            }
            JSONArray kept = new JSONArray();
            for (int i = 0; i < all.length(); i++) {
                JSONObject t = all.optJSONObject(i);
                if (t == null) continue;
                if (remove.contains(t.optString("id", ""))) continue;
                kept.put(t);
            }
            idx.put("tracks", kept);
            DataPaths.write(INDEX_FILE, idx.toString());
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("removed", remove.size());
            out.put("remaining", kept.length());
            return out;
        }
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
        o.put("dir", t.optString("dir", ""));
        o.put("coverUrl", t.optString("coverUrl", ""));
        o.put("ext", t.optString("ext", ""));
        o.put("size", t.optLong("size", 0));
        o.put("mtime", t.optLong("mtime", 0));
        o.put("durationMs", t.optLong("durationMs", 0));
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
            if ("library".equals(src.optString("type", ""))) {
                JSONObject lib = Library.findLib(src.optString("libId", ""));
                if (lib == null || !"local".equals(lib.optString("type", ""))) return null;
                String full = joinRel(src.optString("path", ""), rel);
                return Library.resolveLocalForStream(lib, full).toFile();
            }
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

    private static String joinRel(String base, String rel) throws Exception {
        String a = normalizeRel(base);
        String b = normalizeRel(rel);
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        return a + "/" + b;
    }

    /** 曲目属于引用片库的来源时，返回交给 LibraryRoutes.handleLibraryStream 的 libId + 片库内相对路径。 */
    public static JSONObject libraryStreamTarget(JSONObject track) throws Exception {
        return libraryFileTarget(track, "relPath");
    }

    public static JSONObject libraryCoverTarget(JSONObject track) throws Exception {
        return libraryFileTarget(track, "coverRelPath");
    }

    private static JSONObject libraryFileTarget(JSONObject track, String field) throws Exception {
        if (track == null) return null;
        JSONObject src = findSource(track.optString("sourceId", ""));
        if (src == null || !"library".equals(src.optString("type", ""))) return null;
        String rel = track.optString(field, "");
        if (rel.isEmpty()) return null;
        JSONObject out = new JSONObject();
        out.put("libId", src.optString("libId", ""));
        out.put("path", joinRel(src.optString("path", ""), rel));
        return out;
    }

    public static String readTrackLyric(JSONObject track) throws Exception {
        if (track == null) return "";
        File cached = lyricCacheFile(track.optString("id", ""));
        if (cached.isFile()) return new String(Files.readAllBytes(cached.toPath()), StandardCharsets.UTF_8);
        File local = resolveTrackLyricFile(track);
        if (local != null && local.isFile()) return new String(Files.readAllBytes(local.toPath()), StandardCharsets.UTF_8);
        JSONObject target = libraryFileTarget(track, "lyricRelPath");
        if (target != null) {
            JSONObject lib = Library.findLib(target.optString("libId", ""));
            if (lib != null) {
                try {
                    return Library.readText(lib, target.optString("path", ""), 512 * 1024);
                } catch (Exception ignored) {
                }
            }
        }
        return "";
    }

    public static JSONObject findSource(String id) throws Exception {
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
            if ("rename".equals(action)) {
                String id = jsonStr(body, "id", "");
                String name = jsonStr(body, "name", "");
                if (name.isEmpty()) return err("miss_name", "歌单名称不能为空");
                for (int i = 0; i < pls.length(); i++) {
                    JSONObject p = pls.optJSONObject(i);
                    if (p != null && id.equals(p.optString("id", ""))) {
                        p.put("name", name);
                        saveState(state);
                        return ok("playlist", p);
                    }
                }
                return err("playlist_not_found", "歌单不存在");
            }
            if ("move".equals(action)) {
                String id = jsonStr(body, "id", "");
                String trackId = jsonStr(body, "trackId", "");
                for (int i = 0; i < pls.length(); i++) {
                    JSONObject p = pls.optJSONObject(i);
                    if (p == null || !id.equals(p.optString("id", ""))) continue;
                    JSONArray ids = p.optJSONArray("trackIds");
                    if (ids == null) ids = new JSONArray();
                    List<String> list = new ArrayList<>();
                    for (int j = 0; j < ids.length(); j++) list.add(ids.optString(j, ""));
                    int from = body.has("from") ? body.optInt("from", -1) : list.indexOf(trackId);
                    int delta = body.optInt("delta", 0);
                    int to = body.has("to") ? body.optInt("to", from) : from + delta;
                    if (from < 0 || from >= list.size()) return err("track_not_found", "曲目不在歌单中");
                    to = Math.max(0, Math.min(list.size() - 1, to));
                    if (from != to) {
                        String moved = list.remove(from);
                        list.add(to, moved);
                    }
                    JSONArray nextIds = new JSONArray();
                    for (String tid : list) if (!tid.isEmpty()) nextIds.put(tid);
                    p.put("trackIds", nextIds);
                    saveState(state);
                    return ok("playlist", p);
                }
                return err("playlist_not_found", "歌单不存在");
            }
            if ("importText".equals(action)) {
                String name = jsonStr(body, "name", "导入的歌单");
                String text = body.optString("text", "");
                JSONObject r = importTextPlaylist(pls, name, text);
                pls.put(r.optJSONObject("playlist"));
                state.put("playlists", pls);
                saveState(state);
                r.put("ok", true);
                r.put("playlists", pls);
                return r;
            }
            return ok("playlists", pls);
        }
    }

    private static JSONObject importTextPlaylist(JSONArray pls, String name, String raw) throws Exception {
        String[] lines = (raw == null ? "" : raw).replace("\r\n", "\n").replace('\r', '\n').split("\n");
        List<String> queries = new ArrayList<>();
        String pending = "";
        for (String line0 : lines) {
            String line = line0.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTM3U") || line.startsWith("#PLAYLIST")) continue;
            if (line.startsWith("#EXTINF")) {
                int comma = line.indexOf(',');
                pending = comma >= 0 ? line.substring(comma + 1).trim() : "";
                continue;
            }
            if (line.startsWith("#")) continue;
            String q = pending;
            pending = "";
            if (!q.isEmpty()) {
                if (!q.contains(" - ") && !line.startsWith("http") && !line.startsWith("/")) {
                    q = line;
                }
                queries.add(q);
            } else if (line.startsWith("http") || line.startsWith("/") || line.matches("^[A-Za-z]:[\\\\/].*")) {
                // 单独的文件地址没有标题信息，忽略
            } else {
                queries.add(line);
            }
        }
        JSONArray all = arr(loadIndex(), "tracks");
        JSONArray ids = new JSONArray();
        JSONArray online = new JSONArray();
        Set<String> seen = new HashSet<>();
        int matchedLocal = 0, matchedOnline = 0, unmatched = 0, onlineTries = 0;
        for (String query : queries) {
            if (ids.length() >= 200) break;
            String q = query.replaceFirst("^\\d+[.、)]\\s*", "").trim();
            if (q.isEmpty()) continue;
            JSONObject bestLocal = matchLocalTrack(all, q);
            if (bestLocal != null) {
                String tid = bestLocal.optString("id", "");
                if (!tid.isEmpty() && seen.add(tid)) {
                    ids.put(tid);
                    matchedLocal++;
                }
                continue;
            }
            if (onlineTries >= 20) {
                unmatched++;
                continue;
            }
            onlineTries++;
            try {
                JSONObject search = MusicOnline.searchAll(q, false);
                JSONArray items = search.optJSONArray("items");
                JSONObject pick = null;
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject it = items.optJSONObject(i);
                        if (it != null && !it.optString("remoteId", "").isEmpty()) {
                            pick = it;
                            break;
                        }
                    }
                }
                if (pick == null) {
                    unmatched++;
                    continue;
                }
                String tid = pick.optString("id", "");
                if (tid.isEmpty() || !seen.add(tid)) continue;
                pick.put("online", true);
                ids.put(tid);
                online.put(pick);
                matchedOnline++;
            } catch (Exception e) {
                unmatched++;
            }
        }
        JSONObject pl = new JSONObject();
        pl.put("id", randomId("pl-"));
        pl.put("name", name);
        pl.put("trackIds", ids);
        if (online.length() > 0) pl.put("onlineTracks", online);
        pl.put("source", "import-text");
        pl.put("createdAt", System.currentTimeMillis());
        JSONObject out = new JSONObject();
        out.put("playlist", pl);
        out.put("imported", ids.length());
        out.put("matchedLocal", matchedLocal);
        out.put("matchedOnline", matchedOnline);
        out.put("unmatched", unmatched);
        return out;
    }

    private static JSONObject matchLocalTrack(JSONArray all, String query) {
        String qn = normLoose(query);
        JSONObject contains = null;
        for (int i = 0; i < all.length(); i++) {
            JSONObject t = all.optJSONObject(i);
            if (t == null) continue;
            String title = t.optString("title", "");
            String artist = firstArtist(t);
            String full = normLoose(artist + " - " + title);
            String alt = normLoose(title + " - " + artist);
            if (qn.equals(full) || qn.equals(alt)) return t;
            if (contains == null && !title.isEmpty()
                    && (qn.contains(normLoose(title)) || normLoose(qn).contains(normLoose(title)))) contains = t;
        }
        return contains;
    }

    private static String normLoose(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[\\s\\-_/·.,，。！？、()（）\\[\\]]", "");
    }

    public static JSONObject exportPlaylist(String id, String format) throws Exception {
        JSONObject state = loadState();
        JSONArray pls = arr(state, "playlists");
        JSONObject pl = null;
        for (int i = 0; i < pls.length(); i++) {
            JSONObject p = pls.optJSONObject(i);
            if (p != null && id.equals(p.optString("id", ""))) {
                pl = p;
                break;
            }
        }
        if (pl == null) return err("playlist_not_found", "歌单不存在");
        JSONArray ids = pl.optJSONArray("trackIds");
        if (ids == null) ids = new JSONArray();
        Map<String, JSONObject> online = new HashMap<>();
        JSONArray ot = pl.optJSONArray("onlineTracks");
        if (ot != null) for (int i = 0; i < ot.length(); i++) {
            JSONObject o = ot.optJSONObject(i);
            if (o != null) online.put(o.optString("id", ""), o);
        }
        boolean m3u = "m3u".equalsIgnoreCase(format);
        StringBuilder sb = new StringBuilder();
        if (m3u) {
            sb.append("#EXTM3U\n#PLAYLIST:").append(pl.optString("name", "")).append('\n');
        }
        JSONArray all = arr(loadIndex(), "tracks");
        Map<String, JSONObject> local = new HashMap<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject t = all.optJSONObject(i);
            if (t != null) local.put(t.optString("id", ""), t);
        }
        for (int i = 0; i < ids.length(); i++) {
            String tid = ids.optString(i, "");
            JSONObject t = local.get(tid);
            if (t == null) t = online.get(tid);
            if (t == null) continue;
            String artist = firstArtist(t);
            String title = t.optString("title", "");
            if (m3u) {
                sb.append("#EXTINF:-1,").append(artist).append(" - ").append(title).append('\n');
                if (t.optString("relPath", "").isEmpty() && !t.optString("platform", "").isEmpty()) {
                    sb.append("online:").append(t.optString("platform", "")).append(':')
                            .append(t.optString("remoteId", "")).append('\n');
                } else {
                    sb.append(t.optString("relPath", tid)).append('\n');
                }
            } else {
                if (artist.isEmpty()) sb.append(title).append('\n');
                else sb.append(artist).append(" - ").append(title).append('\n');
            }
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("format", m3u ? "m3u" : "txt");
        out.put("filename", pl.optString("name", "playlist") + (m3u ? ".m3u" : ".txt"));
        out.put("text", sb.toString());
        return out;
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
        if (artist.isEmpty()) {
            JSONArray ar = body.optJSONArray("artists");
            if (ar != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < ar.length(); i++) {
                    String a = ar.optString(i, "");
                    if (a.isEmpty()) continue;
                    if (sb.length() > 0) sb.append(" / ");
                    sb.append(a);
                }
                artist = sb.toString();
            }
        }
        String trackId = jsonStr(body, "trackId", jsonStr(body, "id", ""));
        String ext = deriveExt(url, jsonStr(body, "ext", ""));
        String id = "dl-" + DOWNLOAD_SEQ.incrementAndGet() + "-" + System.currentTimeMillis();
        File dir = DataPaths.dir(DOWNLOAD_DIR).toFile();
        if (!dir.isDirectory()) dir.mkdirs();
        String fileName = id + "." + ext;
        File out = new File(dir, fileName);
        File part = new File(dir, fileName + ".part");
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray downloads = arr(state, "downloads");
            for (int i = 0; i < downloads.length(); i++) {
                JSONObject old = downloads.optJSONObject(i);
                if (old == null) continue;
                if (!trackId.isEmpty() && trackId.equals(old.optString("trackId", ""))) {
                    String st = old.optString("status", "");
                    if ("running".equals(st) || "paused".equals(st) || "queued".equals(st)) {
                        return ok("item", old);
                    }
                    if ("done".equals(st)) {
                        File done = new File(dir, old.optString("file", ""));
                        if (done.isFile()) return ok("item", old);
                    }
                }
            }
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("trackId", trackId);
            item.put("title", title);
            item.put("artist", artist);
            item.put("album", jsonStr(body, "album", ""));
            item.put("coverUrl", jsonStr(body, "coverUrl", ""));
            item.put("platform", jsonStr(body, "platform", ""));
            item.put("remoteId", jsonStr(body, "remoteId", ""));
            item.put("url", url);
            item.put("file", fileName);
            item.put("part", part.getName());
            item.put("ext", ext);
            item.put("status", "running");
            item.put("received", 0);
            item.put("total", 0);
            item.put("attempts", 0);
            item.put("createdAt", System.currentTimeMillis());
            downloads.put(item);
            state.put("downloads", trimDownloads(downloads));
            saveState(state);
            final String fid = id;
            MusicLog.info("music", "download start id=" + fid + " title=" + title);
            spawnDownloadThread(fid, url, out, part, false);
            return ok("item", item);
        }
    }

    private static String deriveExt(String url, String given) {
        String ext = given == null ? "" : given.replaceAll("[^a-zA-Z0-9]", "").toLowerCase(Locale.ROOT);
        if (!ext.isEmpty() && ext.length() <= 5) return ext;
        try {
            String path = new URL(url).getPath();
            int slash = path.lastIndexOf('/');
            String name = slash >= 0 ? path.substring(slash + 1) : path;
            int dot = name.lastIndexOf('.');
            if (dot >= 0) {
                String e = name.substring(dot + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
                if (!e.isEmpty() && e.length() <= 5) return e;
            }
        } catch (Exception ignored) {
        }
        return "mp3";
    }

    private static void spawnDownloadThread(final String id, final String url, final File out, final File part, final boolean resume) {
        Thread th = new Thread(() -> {
            try {
                runDownload(id, url, out, part, resume);
            } catch (Exception e) {
                System.out.println("[music] download thread failed: " + e.getMessage());
                MusicLog.error("music", "download thread failed id=" + id + ": " + e.getMessage());
            }
        }, "meow-music-dl-" + id);
        th.setDaemon(true);
        th.start();
    }

    /** 批量下载：每个条目在后台解析直链后入队；解析失败也会生成 failed 任务便于前端重试。 */
    public static JSONObject startBatchDownloads(JSONObject body) throws Exception {
        JSONArray items = body.optJSONArray("items");
        if (items == null || items.length() == 0) return err("empty_items", "没有可下载的在线曲目");
        final JSONArray copy = new JSONArray();
        for (int i = 0; i < items.length() && copy.length() < 100; i++) {
            JSONObject it = items.optJSONObject(i);
            if (it != null) copy.put(new JSONObject(it.toString()));
        }
        Thread th = new Thread(() -> {
            for (int i = 0; i < copy.length(); i++) {
                JSONObject it = copy.optJSONObject(i);
                if (it == null) continue;
                try {
                    String url = it.optString("url", it.optString("resolvedUrl", ""));
                    if (url.isEmpty()) {
                        JSONObject r = MusicLx.resolve(it);
                        if (!r.optBoolean("ok", false)) {
                            recordFailedDownload(it, r.optString("msg", "解析失败"));
                            continue;
                        }
                        url = r.optString("url", "");
                        if (!it.optString("ext", "").isEmpty()) {
                            // 保留原 ext，URL 参数不一定带扩展名
                        } else if (!r.optString("format", "").isEmpty()) {
                            it.put("ext", r.optString("format", ""));
                        }
                    }
                    JSONObject req = new JSONObject(it.toString());
                    req.put("url", url);
                    if (req.optString("trackId", "").isEmpty()) req.put("trackId", it.optString("id", ""));
                    startDownload(req);
                } catch (Exception e) {
                    recordFailedDownload(it, e.getMessage() == null ? "下载失败" : e.getMessage());
                }
            }
        }, "meow-music-dl-batch");
        th.setDaemon(true);
        th.start();
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("queued", copy.length());
        out.put("msg", "已加入批量下载队列");
        return out;
    }

    private static void recordFailedDownload(JSONObject it, String error) {
        try {
            synchronized (LOCK) {
                JSONObject state = loadState();
                JSONArray downloads = arr(state, "downloads");
                JSONObject item = new JSONObject();
                item.put("id", "dl-" + DOWNLOAD_SEQ.incrementAndGet() + "-" + System.currentTimeMillis());
                item.put("trackId", it.optString("trackId", it.optString("id", "")));
                item.put("title", it.optString("title", "在线歌曲"));
                item.put("artist", it.optString("artist", ""));
                JSONArray ar = it.optJSONArray("artists");
                if (ar != null && ar.length() > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < ar.length(); i++) {
                        if (i > 0) sb.append(" / ");
                        sb.append(ar.optString(i, ""));
                    }
                    item.put("artist", sb.toString());
                }
                item.put("platform", it.optString("platform", ""));
                item.put("remoteId", it.optString("remoteId", ""));
                item.put("url", it.optString("url", ""));
                item.put("status", "failed");
                item.put("received", 0);
                item.put("total", 0);
                item.put("error", error == null ? "解析失败" : error);
                item.put("createdAt", System.currentTimeMillis());
                downloads.put(item);
                state.put("downloads", trimDownloads(downloads));
                saveState(state);
            }
        } catch (Exception ignored) {
        }
    }

    private static JSONArray trimDownloads(JSONArray arr) throws Exception {
        // keep newest 100
        while (arr.length() > 100) arr.remove(0);
        return arr;
    }

    private static void runDownload(String id, String url, File out, File part, boolean resume) throws Exception {
        HttpURLConnection c = null;
        InputStream in = null;
        OutputStream os = null;
        long got = 0;
        long total = 0;
        try {
            boolean append = resume && part.isFile() && part.length() > 0;
            long existing = append ? part.length() : 0;
            if (!append) {
                try {
                    if (part.exists()) part.delete();
                } catch (Exception ignored) {
                }
            }
            c = (HttpURLConnection) Outbound.open(new URL(url));
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 MeowMusic/1.0");
            if (append) c.setRequestProperty("Range", "bytes=" + existing + "-");
            int code = c.getResponseCode();
            boolean partial = append && code == 206;
            if (!partial && (code < 200 || code >= 300)) throw new java.io.IOException("HTTP " + code);
            if (partial) {
                got = existing;
                long cl = c.getContentLengthLong();
                String cr = c.getHeaderField("Content-Range");
                long parsedTotal = 0;
                if (cr != null && cr.contains("/")) {
                    try {
                        parsedTotal = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
                    } catch (Exception ignored) {
                    }
                }
                total = parsedTotal > 0 ? parsedTotal : (cl > 0 ? existing + cl : 0);
                os = new FileOutputStream(part, true);
            } else {
                got = 0;
                total = c.getContentLengthLong();
                os = new FileOutputStream(part, false);
            }
            DL_CONN.put(id, c);
            updateDownloadProgress(id, "running", got, total, "");
            in = c.getInputStream();
            byte[] buf = new byte[16 * 1024];
            long last = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                if (DL_CANCELED.contains(id)) {
                    closeQuietly(in, os);
                    in = null;
                    os = null;
                    try {
                        if (part.exists()) part.delete();
                    } catch (Exception ignored) {
                    }
                    updateDownloadProgress(id, "canceled", 0, total, "");
                    return;
                }
                if (DL_PAUSED.contains(id)) {
                    closeQuietly(in, os);
                    in = null;
                    os = null;
                    updateDownloadProgress(id, "paused", got, total, "");
                    return;
                }
                os.write(buf, 0, n);
                got += n;
                if (System.currentTimeMillis() - last > 400) {
                    last = System.currentTimeMillis();
                    updateDownloadProgress(id, "running", got, total, "");
                }
            }
            os.flush();
            closeQuietly(in, os);
            in = null;
            os = null;
            if (DL_CANCELED.contains(id)) {
                if (part.exists()) part.delete();
                updateDownloadProgress(id, "canceled", 0, total, "");
                return;
            }
            if (DL_PAUSED.contains(id)) {
                updateDownloadProgress(id, "paused", got, total, "");
                return;
            }
            try {
                Files.move(part.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(part.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            updateDownloadProgress(id, "done", got, total > 0 ? total : got, "");
            enforceQuota(id);
            MusicLog.count("music.download", true);
            MusicLog.info("music", "download done id=" + id + " bytes=" + got);
        } catch (Exception e) {
            closeQuietly(in, os);
            if (DL_CANCELED.contains(id)) {
                try {
                    if (part.exists()) part.delete();
                } catch (Exception ignored) {
                }
                updateDownloadProgress(id, "canceled", 0, total, "");
            } else if (DL_PAUSED.contains(id)) {
                updateDownloadProgress(id, "paused", part.isFile() ? part.length() : got, total, "");
            } else {
                updateDownloadProgress(id, "failed", part.isFile() ? part.length() : got, total,
                        e.getMessage() == null ? "下载失败" : e.getMessage());
                MusicLog.count("music.download", false);
                MusicLog.warn("music", "download failed id=" + id + ": " + e.getMessage());
            }
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            try {
                if (os != null) os.close();
            } catch (Exception ignored) {
            }
            DL_CONN.remove(id);
            if (c != null) c.disconnect();
        }
    }

    private static void closeQuietly(InputStream in, OutputStream os) {
        try {
            if (in != null) in.close();
        } catch (Exception ignored) {
        }
        try {
            if (os != null) os.close();
        } catch (Exception ignored) {
        }
    }

    private static void updateDownloadProgress(String id, String status, long received, long total, String error) throws Exception {
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray arr = arr(state, "downloads");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !id.equals(o.optString("id", ""))) continue;
                o.put("status", status);
                o.put("received", received);
                o.put("total", total);
                o.put("updatedAt", System.currentTimeMillis());
                if (error != null && !error.isEmpty()) o.put("error", error);
                else o.remove("error");
            }
            saveState(state);
        }
    }

    /** 暂停正在进行的下载（保留 .part 断点，可继续）。 */
    public static JSONObject pauseDownload(String id) throws Exception {
        DL_PAUSED.add(id);
        HttpURLConnection c = DL_CONN.get(id);
        if (c != null) {
            try {
                c.disconnect();
            } catch (Exception ignored) {
            }
        }
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray arr = arr(state, "downloads");
            JSONObject found = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !id.equals(o.optString("id", ""))) continue;
                found = o;
                if ("running".equals(o.optString("status", "")) || "queued".equals(o.optString("status", ""))) {
                    o.put("status", "paused");
                }
            }
            saveState(state);
            return found == null ? err("download_missing", "下载任务不存在") : ok("item", found);
        }
    }

    /** 继续已暂停/失败的任务；有分片时带 Range 断点续传，否则从头下载。 */
    public static JSONObject resumeDownload(String id) throws Exception {
        File dir = DataPaths.dir(DOWNLOAD_DIR).toFile();
        JSONObject item;
        File out;
        File part;
        String url;
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray arr = arr(state, "downloads");
            item = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && id.equals(o.optString("id", ""))) {
                    item = o;
                    break;
                }
            }
            if (item == null) return err("download_missing", "下载任务不存在");
            if ("done".equals(item.optString("status", ""))) return ok("item", item);
            DL_PAUSED.remove(id);
            DL_CANCELED.remove(id);
            url = item.optString("url", "");
            if (url.isEmpty()) return err("miss_url", "缺少下载地址");
            String file = item.optString("file", "");
            out = new File(dir, file);
            part = new File(dir, item.optString("part", file + ".part"));
            item.put("status", "running");
            item.put("attempts", item.optInt("attempts", 0) + 1);
            item.remove("error");
            saveState(state);
        }
        spawnDownloadThread(id, url, out, part, part.isFile() && part.length() > 0);
        return ok("item", item);
    }

    public static JSONObject cancelDownload(String id) throws Exception {
        DL_CANCELED.add(id);
        DL_PAUSED.remove(id);
        HttpURLConnection c = DL_CONN.get(id);
        if (c != null) {
            try {
                c.disconnect();
            } catch (Exception ignored) {
            }
        }
        File dir = DataPaths.dir(DOWNLOAD_DIR).toFile();
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray arr = arr(state, "downloads");
            JSONObject found = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !id.equals(o.optString("id", ""))) continue;
                found = o;
                File part = new File(dir, o.optString("part", o.optString("file", "") + ".part"));
                try {
                    if (part.exists()) part.delete();
                } catch (Exception ignored) {
                }
                o.put("status", "canceled");
            }
            saveState(state);
            return found == null ? err("download_missing", "下载任务不存在") : ok("item", found);
        }
    }

    public static JSONObject downloadsList() throws Exception {
        JSONObject state = loadState();
        JSONArray arr = state.optJSONArray("downloads");
        if (arr == null) arr = new JSONArray();
        long used = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if ("done".equals(o.optString("status", ""))) {
                File f = new File(DataPaths.dir(DOWNLOAD_DIR).toFile(), o.optString("file", ""));
                if (f.isFile()) used += f.length();
            }
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("items", arr);
        out.put("bytesUsed", used);
        out.put("quotaMb", quotaMb(state));
        return out;
    }

    private static int quotaMb(JSONObject state) {
        int mb = state.optInt("downloadQuotaMb", 1024);
        return mb < 64 ? 64 : Math.min(mb, 102400);
    }

    public static JSONObject setDownloadQuota(JSONObject body) throws Exception {
        int mb = body.optInt("quotaMb", 1024);
        mb = Math.max(64, Math.min(102400, mb));
        synchronized (LOCK) {
            JSONObject state = loadState();
            state.put("downloadQuotaMb", mb);
            saveState(state);
        }
        return downloadsList();
    }

    /** 超出配额时按完成时间从旧到新删除，当前刚完成的 id 先保留。 */
    private static void enforceQuota(String keepId) {
        try {
            long limit = 1024L * 1024L * 1024L;
            synchronized (LOCK) {
                JSONObject state = loadState();
                JSONArray arr = arr(state, "downloads");
                limit = quotaMb(state) * 1024L * 1024L;
                File dir = DataPaths.dir(DOWNLOAD_DIR).toFile();
                List<JSONObject> done = new ArrayList<>();
                long used = 0;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null || !"done".equals(o.optString("status", ""))) continue;
                    File f = new File(dir, o.optString("file", ""));
                    long len = f.isFile() ? f.length() : 0;
                    used += len;
                    o.put("_size", len);
                    done.add(o);
                }
                Collections.sort(done, new Comparator<JSONObject>() {
                    public int compare(JSONObject a, JSONObject b) {
                        return Long.compare(a.optLong("updatedAt", a.optLong("createdAt", 0)),
                                b.optLong("updatedAt", b.optLong("createdAt", 0)));
                    }
                });
                Set<String> removeIds = new HashSet<>();
                for (JSONObject o : done) {
                    if (used <= limit) break;
                    String did = o.optString("id", "");
                    if (did.equals(keepId)) continue;
                    long len = o.optLong("_size", 0);
                    File f = new File(dir, o.optString("file", ""));
                    try {
                        if (f.isFile()) f.delete();
                    } catch (Exception ignored) {
                    }
                    removeIds.add(did);
                    used -= len;
                }
                JSONArray kept = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    o.remove("_size");
                    if (removeIds.contains(o.optString("id", ""))) continue;
                    kept.put(o);
                }
                state.put("downloads", kept);
                saveState(state);
            }
        } catch (Exception ignored) {
        }
    }

    public static JSONObject deleteDownload(String id) throws Exception {
        DL_CANCELED.add(id);
        HttpURLConnection c = DL_CONN.get(id);
        if (c != null) {
            try {
                c.disconnect();
            } catch (Exception ignored) {
            }
        }
        synchronized (LOCK) {
            JSONObject state = loadState();
            JSONArray arr = arr(state, "downloads");
            JSONArray next = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (id.equals(o.optString("id", ""))) {
                    File dir = DataPaths.dir(DOWNLOAD_DIR).toFile();
                    try {
                        File f = new File(dir, o.optString("file", ""));
                        if (f.isFile()) f.delete();
                        File part = new File(dir, o.optString("part", o.optString("file", "") + ".part"));
                        if (part.isFile()) part.delete();
                    } catch (Exception ignored) {
                    }
                    DL_PAUSED.remove(id);
                    DL_CANCELED.remove(id);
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

    /** 在线曲目已有离线下载时返回本地文件地址（播放优先走本地，不再依赖在线源）。 */
    public static String offlineDownloadUrl(String trackId) throws Exception {
        JSONObject item = findDoneDownload(trackId);
        if (item == null) return "";
        File f = new File(DataPaths.dir(DOWNLOAD_DIR).toFile(), item.optString("file", ""));
        if (!f.isFile()) return "";
        return "/api/music/downloads/file?id=" + URLEncoder.encode(item.optString("id", ""), "UTF-8");
    }

    public static File resolveOfflineCache(JSONObject track) throws Exception {
        if (track == null) return null;
        JSONObject item = findDoneDownload(track.optString("id", ""));
        if (item == null) return null;
        File f = new File(DataPaths.dir(DOWNLOAD_DIR).toFile(), item.optString("file", ""));
        return f.isFile() ? f : null;
    }

    private static JSONObject findDoneDownload(String trackId) throws Exception {
        if (trackId == null || trackId.isEmpty()) return null;
        JSONArray arr = loadState().optJSONArray("downloads");
        if (arr == null) return null;
        for (int i = arr.length() - 1; i >= 0; i--) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if ("done".equals(o.optString("status", ""))
                    && trackId.equals(o.optString("trackId", ""))) return o;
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