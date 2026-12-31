package org.scijava.nativelib;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;

/** 最小实现：从 unicorn jar 的 natives/<platform>/ 取原生库，按内容哈希落盘后 System.load。 */
public class NativeLoader {
    public static void loadLibrary(String libName, String[] searchPaths) throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        String platform, fileName;
        if (os.contains("win")) {
            platform = arch.contains("64") ? "windows_64" : "windows_32";
            fileName = libName + ".dll";
        } else if (os.contains("mac") || os.contains("darwin")) {
            platform = arch.contains("aarch64") ? "osx_arm64" : "osx_64";
            fileName = "lib" + libName + ".dylib";
        } else {
            platform = arch.contains("aarch64") ? "linux_arm64" : "linux_64";
            fileName = "lib" + libName + ".so";
        }
        String resource = "natives/" + platform + "/" + fileName;
        InputStream in = NativeLoader.class.getClassLoader().getResourceAsStream(resource);
        if (in == null) throw new IOException("native library not found: " + resource);
        byte[] bytes;
        try (InputStream i = in) { bytes = i.readAllBytes(); }
        String hash = sha256(bytes).substring(0, 16);
        File dir = nativeRoot(hash);
        File target = new File(dir, fileName);
        if (!target.isFile() || target.length() != bytes.length) {
            File tmp = File.createTempFile("native-", ".part", dir);
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(bytes); }
            Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        System.load(target.getAbsolutePath());
        System.out.println("[NativeLoader] " + resource + " -> " + target);
    }
    /**
     * 选一个真正可写的落盘目录：fpk 的 meow 用户没有 /home/meow（且 /home 只读），
     * 只认 user.home 会让 System.load 永远不执行，后面报 nativeInitialize UnsatisfiedLinkError。
     */
    private static File nativeRoot(String hash) throws IOException {
        String sep = File.separator;
        String tmp = System.getProperty("java.io.tmpdir", "/tmp");
        java.util.List<String> bases = new java.util.ArrayList<>();
        String prop = System.getProperty("meow.guard.nativeDir");
        if (prop != null && !prop.trim().isEmpty()) bases.add(prop.trim());
        String env = System.getenv("MEOW_GUARD_NATIVE_DIR");
        if (env != null && !env.trim().isEmpty()) bases.add(env.trim());
        String home = System.getProperty("user.home", "");
        if (!home.trim().isEmpty()) bases.add(home + sep + ".meow-guard-native");
        bases.add(tmp + sep + "meow-guard-native");
        for (String b : bases) {
            try {
                File root = new File(b);
                File d = new File(root, hash);
                if (d.isDirectory() || d.mkdirs()) {
                    if (d.canWrite()) return d;
                }
            } catch (Throwable ignored) { /* 换下一个 */ }
        }
        throw new IOException("mkdir failed: no writable native dir (tmp=" + tmp + ")");
    }

    private static String sha256(byte[] b) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) { return "x"; }
    }
}
