package android.os;

/**
 * JVM 宿主的最小 Looper 桩：保留主 Looper 单例与线程级 ThreadLocal，
 * prepare/prepareMainLooper 幂等不抛异常，loop/quit 为非阻塞空操作，
 * 避免外部 spider 线程卡死或因缺 myLooper() 触发 NoSuchMethodError。
 */
public class Looper {
    /**
     * 主 Looper 单例。thread 取类加载线程——宿主主路径在主线程加载，等同主线程；
     * 若类首次被 worker 线程加载，getThread()/isCurrentThread() 会指向那个 worker
     * （桩语义，不模拟真 Android 主线程消息循环）。
     */
    private static final Looper MAIN_LOOPER = new Looper(Thread.currentThread());
    private static final ThreadLocal<Looper> THREAD_LOCAL = new ThreadLocal<>();

    private final Thread thread;

    private Looper(Thread thread) {
        this.thread = thread;
    }

    public static Looper getMainLooper() {
        return MAIN_LOOPER;
    }

    public static Looper myLooper() {
        return THREAD_LOCAL.get();
    }

    public static void prepare() {
        if (THREAD_LOCAL.get() == null) {
            THREAD_LOCAL.set(new Looper(Thread.currentThread()));
        }
    }

    public static void prepareMainLooper() {
        if (THREAD_LOCAL.get() == null) {
            THREAD_LOCAL.set(MAIN_LOOPER);
        }
    }

    public static void loop() {
    }

    public void quit() {
    }

    public void quitSafely() {
    }

    public Thread getThread() {
        return thread;
    }

    public boolean isCurrentThread() {
        return Thread.currentThread() == thread;
    }
}
