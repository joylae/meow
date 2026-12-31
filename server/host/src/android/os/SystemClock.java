package android.os;

/** JVM 宿主时钟桩：补齐 uptimeMillis 等 Handler/postDelayed 常用入口。 */
public class SystemClock {
    public static long uptimeMillis() {
        return System.currentTimeMillis();
    }

    public static long elapsedRealtime() {
        return System.currentTimeMillis();
    }

    public static long elapsedRealtimeNanos() {
        return System.nanoTime();
    }

    public static long currentThreadTimeMillis() {
        return System.nanoTime() / 1_000_000L;
    }

    public static void sleep(long ms) {
        try {
            Thread.sleep(Math.max(0L, ms));
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
