package core;

import org.json.JSONObject;
import platform.Headers;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 音响兼容音频流：把本地曲目按需转成 MP3 缓存后，通过带 LAN 令牌的只读端点提供给音响。
 *
 * <p>用途：部分小爱/老 DLNA 音响不接受 FLAC/WAV/APE 等原始格式，可在「音响与输出」把
 * 本地曲目输出切到「兼容转码 MP3」。在线曲目暂不转码（代理流格式多、带鉴权头，后续再做）。
 */
public final class SpeakerAudio {

    private SpeakerAudio() {
    }

    private static final String CONFIG_FILE = "speaker-config.json";

    public static String audioMode() {
        try {
            String raw = DataPaths.read(CONFIG_FILE);
            if (raw == null || raw.trim().isEmpty()) return "auto";
            String m = new JSONObject(raw).optString("audioMode", "auto").trim().toLowerCase();
            return "mp3".equals(m) ? "mp3" : "auto";
        } catch (Exception e) {
            return "auto";
        }
    }

    public static void setAudioMode(String mode) throws Exception {
        String m = "mp3".equalsIgnoreCase(mode == null ? "" : mode.trim()) ? "mp3" : "auto";
        JSONObject cfg = loadConfig();
        cfg.put("audioMode", m);
        saveConfig(cfg);
    }

    public static JSONObject loadConfig() {
        try {
            String raw = DataPaths.read(CONFIG_FILE);
            if (raw != null && !raw.trim().isEmpty()) return new JSONObject(raw);
        } catch (Exception ignored) {
        }
        return new JSONObject();
    }

    public static void saveConfig(JSONObject cfg) {
        try {
            DataPaths.write(CONFIG_FILE, cfg.toString(2));
        } catch (Exception ignored) {
        }
    }

    public static JSONObject state() throws Exception {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("audioMode", audioMode());
        out.put("ffmpegAvailable", !Transcode.ffmpegPath().isEmpty());
        return out;
    }

    /** 生成（或复用）MP3 缓存文件；没有 ffmpeg 或转码失败抛明确异常。 */
    public static File ensureMp3(JSONObject track, File source) throws Exception {
        String id = track == null ? "" : track.optString("id", "");
        if (source == null || !source.isFile()) throw new Exception("本地曲目文件不存在");
        String key = md5(id + "|" + source.length() + "|" + source.lastModified());
        Path dir = DataPaths.dir("cache/speaker-audio");
        Files.createDirectories(dir);
        Path out = dir.resolve(key + ".mp3");
        if (Files.isRegularFile(out) && Files.size(out) > 1024) return out.toFile();
        String ff = Transcode.ffmpegPath();
        if (ff.isEmpty()) throw new Exception("当前后端没有 ffmpeg，无法转码 MP3；可安装 FFmpeg 插件或把输出格式改回原格式");
        Path tmp = dir.resolve(key + ".tmp.mp3");
        Files.deleteIfExists(tmp);
        List<String> cmd = new ArrayList<String>();
        cmd.add(ff);
        cmd.add("-y");
        cmd.add("-v");
        cmd.add("error");
        cmd.add("-i");
        cmd.add(source.getAbsolutePath());
        cmd.add("-vn");
        cmd.add("-acodec");
        cmd.add("libmp3lame");
        cmd.add("-b:a");
        cmd.add("192k");
        cmd.add("-f");
        cmd.add("mp3");
        cmd.add(tmp.toString());
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process proc = p;
            final StringBuilder log = new StringBuilder();
            Thread drain = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        int n = 0;
                        while ((line = r.readLine()) != null && n < 20) {
                            log.append(line).append('\n');
                            n++;
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
            drain.setDaemon(true);
            drain.start();
            if (!p.waitFor(120, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new Exception("音频转码超时（120 秒）");
            }
            if (p.exitValue() != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) < 512) {
                String detail = log.length() > 0 ? "：" + log.toString().trim() : "";
                throw new Exception("音频转码失败（ffmpeg exit=" + p.exitValue() + "）" + detail);
            }
            try {
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
            }
            return out.toFile();
        } finally {
            if (p != null && p.isAlive()) p.destroyForcibly();
            try {
                Files.deleteIfExists(tmp);
            } catch (Exception ignored) {
            }
        }
    }

    /** 在线曲目转 MP3：ffmpeg 直接读 URL，缓存键用曲目 id + URL 哈希，供音响通过 /api/speaker/audio 拉取。 */
    public static String ensureMp3Url(JSONObject track, String url) throws Exception {
        String id = track == null ? "" : track.optString("id", "");
        String key = "u-" + md5(id + "|" + url);
        Path dir = DataPaths.dir("cache/speaker-audio");
        Files.createDirectories(dir);
        Path out = dir.resolve(key + ".mp3");
        if (Files.isRegularFile(out) && Files.size(out) > 1024) return key;
        String ff = Transcode.ffmpegPath();
        if (ff.isEmpty()) throw new Exception("当前后端没有 ffmpeg，无法转码在线曲目；可安装 FFmpeg 插件或关闭兼容转码 MP3");
        Path tmp = dir.resolve(key + ".tmp.mp3");
        Files.deleteIfExists(tmp);
        List<String> cmd = new ArrayList<String>();
        cmd.add(ff);
        cmd.add("-y");
        cmd.add("-v");
        cmd.add("error");
        cmd.add("-i");
        cmd.add(url);
        cmd.add("-vn");
        cmd.add("-acodec");
        cmd.add("libmp3lame");
        cmd.add("-b:a");
        cmd.add("192k");
        cmd.add("-f");
        cmd.add("mp3");
        cmd.add(tmp.toString());
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process proc = p;
            final StringBuilder log = new StringBuilder();
            Thread drain = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        int n = 0;
                        while ((line = r.readLine()) != null && n < 20) {
                            log.append(line).append('\n');
                            n++;
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
            drain.setDaemon(true);
            drain.start();
            if (!p.waitFor(120, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new Exception("在线音频转码超时（120 秒）");
            }
            if (p.exitValue() != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) < 512) {
                String detail = log.length() > 0 ? "：" + log.toString().trim() : "";
                throw new Exception("在线音频转码失败（ffmpeg exit=" + p.exitValue() + "）" + detail);
            }
            try {
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
            }
            return key;
        } finally {
            if (p != null && p.isAlive()) p.destroyForcibly();
            try {
                Files.deleteIfExists(tmp);
            } catch (Exception ignored) {
            }
        }
    }

    /** 把缓存 MP3 以支持 Range 的方式写给音响（LAN 端只需要 ct 令牌）。 */
    public static void serve(platform.HttpExchange ex, String trackId) throws Exception {
        if (trackId != null && trackId.startsWith("u-") && trackId.matches("^u-[a-f0-9]{8,64}$")) {
            Path cached = DataPaths.dir("cache/speaker-audio").resolve(trackId + ".mp3");
            if (Files.isRegularFile(cached)) {
                writeFile(ex, cached.toFile(), "audio/mpeg");
                return;
            }
            writeJson(ex, 404, "{\"ok\":false,\"code\":\"download_missing\",\"msg\":\"在线转码缓存不存在\"}");
            return;
        }
        JSONObject t = MusicLibrary.findTrack(trackId);
        if (t == null) {
            writeJson(ex, 404, "{\"ok\":false,\"code\":\"track_missing\",\"msg\":\"曲目不存在\"}");
            return;
        }
        File src = MusicLibrary.resolveTrackFile(t);
        if (src == null || !src.isFile()) {
            writeJson(ex, 404, "{\"ok\":false,\"code\":\"track_missing\",\"msg\":\"文件不存在\"}");
            return;
        }
        File mp3;
        try {
            mp3 = ensureMp3(t, src);
        } catch (Exception e) {
            writeJson(ex, 500, new JSONObject().put("ok", false).put("code", "transcode_failed").put("msg", e.getMessage()).toString());
            return;
        }
        writeFile(ex, mp3, "audio/mpeg");
    }

    private static void writeFile(platform.HttpExchange ex, File f, String mime) throws Exception {
        long total = f.length();
        Headers out = ex.getResponseHeaders();
        out.set("Accept-Ranges", "bytes");
        out.set("Content-Type", mime);
        out.set("Cache-Control", "private, max-age=3600");
        long start = 0;
        long end = total - 1;
        boolean partial = false;
        String range = ex.getRequestHeaders().getFirst("Range");
        if (range != null && range.startsWith("bytes=")) {
            String spec = range.substring(6).split(",")[0].trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    String a = spec.substring(0, dash).trim();
                    String b = spec.substring(dash + 1).trim();
                    if (a.isEmpty()) {
                        long n = Long.parseLong(b);
                        start = Math.max(0, total - n);
                    } else {
                        start = Long.parseLong(a);
                    }
                    if (!b.isEmpty()) end = Math.min(total - 1, Long.parseLong(b));
                    if (start > end || start >= total) {
                        out.set("Content-Range", "bytes */" + total);
                        ex.sendResponseHeaders(416, -1);
                        ex.close();
                        return;
                    }
                    partial = true;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        long len = end - start + 1;
        if (partial) out.set("Content-Range", "bytes " + start + "-" + end + "/" + total);
        ex.sendResponseHeaders(partial ? 206 : 200, len);
        try (OutputStream os = ex.getResponseBody(); RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(start);
            byte[] buf = new byte[65536];
            long left = len;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) break;
                os.write(buf, 0, n);
                left -= n;
            }
        } catch (Exception ignored) {
        } finally {
            try {
                ex.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void writeJson(platform.HttpExchange ex, int code, String json) throws Exception {
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        ex.close();
    }

    private static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
}
