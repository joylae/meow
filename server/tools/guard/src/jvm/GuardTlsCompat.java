package jvm;

import java.security.Security;

/**
 * Guard companion 的公共 TLS 兼容开关。
 *
 * 部分国内老源站/ CDN 只支持旧 TLS 协议或旧套件，JDK 17 默认把 TLSv1/1.1 和
 * 3DES 等列进 jdk.tls.disabledAlgorithms，表现为 SSLHandshakeException。
 * 这里只放开协议/套件枚举，不关闭证书链与主机名校验（信任仍走系统 cacerts）；
 * 仅在 companion 子进程启动时执行，不影响宿主 ApiServer 的其它 HTTP 请求。
 */
final class GuardTlsCompat {
    private GuardTlsCompat() {}

    static void install() {
        try {
            String disabled = Security.getProperty("jdk.tls.disabledAlgorithms");
            if (disabled != null && !disabled.isEmpty()) {
                java.util.List<String> keep = new java.util.ArrayList<>();
                for (String raw : disabled.split(",")) {
                    String t = raw.trim();
                    if (t.isEmpty()) continue;
                    // 只放开老源站常见的协议/套件；SSLv3 仍禁用，证书链/主机名校验完全不动
                    if (t.equals("TLSv1") || t.equals("TLSv1.1") || t.equals("3DES_EDE_CBC")
                            || t.equals("TLS_RSA_*") || t.equals("RC4") || t.equals("DES")) continue;
                    keep.add(t);
                }
                Security.setProperty("jdk.tls.disabledAlgorithms", String.join(", ", keep));
            }
        } catch (Throwable ignored) { /* 安全策略禁止修改时保持 JDK 默认 */ }
        try {
            String p = "TLSv1.3,TLSv1.2,TLSv1.1,TLSv1";
            System.setProperty("jdk.tls.client.protocols", p);
            System.setProperty("https.protocols", p);
        } catch (Throwable ignored) { /* ignore */ }
    }
}
