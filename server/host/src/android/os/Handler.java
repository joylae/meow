package android.os;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * JVM 宿主的最小 Handler 桩。
 *
 * <p>很多 TVBox JAR spider 会用 {@code new Handler(Looper.getMainLooper()) { handleMessage(...) }}
 * 处理异步请求、延迟重试、定时刷新；原先的桩只保证方法签名存在，消息直接丢弃、
 * postDelayed 立即执行，导致依赖回调的源拿不到结果或提前触发。这里补齐：
 * 消息 what/obj 保留、handleMessage/Callback 分发、延迟投递与 remove 系列。
 *
 * <p>调度使用独立的单线程 daemon，不阻塞主线程，也不按 Looper 线程绑定；
 * 外部 spider 在回调里抛异常会被吞掉并打到 stderr，不让整个调度线程退出。
 */
public class Handler {

    /** 与 android.os.Handler.Callback 同签名，供 jar 里匿名实现/反射使用。 */
    public interface Callback {
        boolean handleMessage(Message msg);
    }

    private static final ScheduledThreadPoolExecutor EXEC =
            new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "meow-handler");
                    t.setDaemon(true);
                    return t;
                }
            });

    static {
        EXEC.setRemoveOnCancelPolicy(true);
    }

    private static final class Pending {
        Runnable body;
        int what = -1;
        boolean matchWhat;
        Object token;
        ScheduledFuture<?> future;
    }

    private final Looper looper;
    private final Callback callback;
    private final List<Pending> pending = new ArrayList<>();

    public Handler() {
        this(Looper.myLooper() != null ? Looper.myLooper() : Looper.getMainLooper(), null);
    }

    public Handler(Looper looper) {
        this(looper, null);
    }

    public Handler(Callback callback) {
        this(Looper.myLooper() != null ? Looper.myLooper() : Looper.getMainLooper(), callback);
    }

    public Handler(Looper looper, Callback callback) {
        this.looper = looper != null ? looper : Looper.getMainLooper();
        this.callback = callback;
    }

    public Looper getLooper() {
        return looper;
    }

    /**
     * 子类覆写此方法接收 sendMessage/sendEmptyMessage 的消息（真 Android 语义）。
     * 默认空实现，保证只把 Handler 当占位符的源行为不变。
     */
    public void handleMessage(Message msg) {
    }

    public boolean post(Runnable r) {
        return postDelayed(r, 0L);
    }

    public boolean postDelayed(Runnable r, long delayMillis) {
        if (r == null) return false;
        schedule(r, Math.max(0L, delayMillis), -1, false, null);
        return true;
    }

    public boolean postAtFrontOfQueue(Runnable r) {
        return post(r);
    }

    public boolean postAtTime(Runnable r, long uptimeMillis) {
        return postAtTime(r, null, uptimeMillis);
    }

    public boolean postAtTime(Runnable r, Object token, long uptimeMillis) {
        if (r == null) return false;
        long delay = uptimeMillis - SystemClock.uptimeMillis();
        schedule(r, Math.max(0L, delay), -1, false, token);
        return true;
    }

    public boolean sendMessage(Message msg) {
        if (msg == null) return false;
        msg.target = this;
        if (msg.callback != null) return post(msg.callback);
        long delay = msg.when > 0L ? Math.max(0L, msg.when - SystemClock.uptimeMillis()) : 0L;
        return enqueueMessage(msg, delay);
    }

    public boolean sendMessageDelayed(Message msg, long delayMillis) {
        if (msg == null) return false;
        return sendMessageAtTime(msg, SystemClock.uptimeMillis() + Math.max(0L, delayMillis));
    }

    public boolean sendMessageAtTime(Message msg, long uptimeMillis) {
        if (msg == null) return false;
        msg.when = uptimeMillis;
        return sendMessage(msg);
    }

    public boolean sendMessageAtFrontOfQueue(Message msg) {
        if (msg == null) return false;
        msg.when = 0L;
        return sendMessage(msg);
    }

    public boolean sendEmptyMessage(int what) {
        return sendMessage(Message.obtain(this, what));
    }

    public boolean sendEmptyMessageDelayed(int what, long delayMillis) {
        return sendMessageDelayed(Message.obtain(this, what), delayMillis);
    }

    public boolean sendEmptyMessageAtTime(int what, long uptimeMillis) {
        return sendMessageAtTime(Message.obtain(this, what), uptimeMillis);
    }

    public Message obtainMessage() {
        return Message.obtain(this);
    }

    public Message obtainMessage(int what) {
        return Message.obtain(this, what);
    }

    public Message obtainMessage(int what, Object obj) {
        return Message.obtain(this, what, obj);
    }

    public Message obtainMessage(int what, int arg1, int arg2) {
        return Message.obtain(this, what, arg1, arg2);
    }

    public Message obtainMessage(int what, int arg1, int arg2, Object obj) {
        return Message.obtain(this, what, arg1, arg2, obj);
    }

    public void removeCallbacks(Runnable r) {
        removeCallbacks(r, null);
    }

    public void removeCallbacks(Runnable r, Object token) {
        if (r == null) return;
        synchronized (pending) {
            for (int i = pending.size() - 1; i >= 0; i--) {
                Pending p = pending.get(i);
                if (p.matchWhat || p.body != r) continue;
                if (token != null && p.token != token) continue;
                cancelLocked(i, p);
            }
        }
    }

    public void removeMessages(int what) {
        removeMessages(what, null);
    }

    public void removeMessages(int what, Object object) {
        synchronized (pending) {
            for (int i = pending.size() - 1; i >= 0; i--) {
                Pending p = pending.get(i);
                if (!p.matchWhat || p.what != what) continue;
                if (object != null && p.token != object) continue;
                cancelLocked(i, p);
            }
        }
    }

    public void removeCallbacksAndMessages(Object token) {
        synchronized (pending) {
            for (int i = pending.size() - 1; i >= 0; i--) {
                Pending p = pending.get(i);
                if (token == null || p.token == token) cancelLocked(i, p);
            }
        }
    }

    public boolean hasMessages(int what) {
        return hasMessages(what, null);
    }

    public boolean hasMessages(int what, Object object) {
        synchronized (pending) {
            for (Pending p : pending) {
                if (!p.matchWhat || p.what != what) continue;
                if (object != null && p.token != object) continue;
                return true;
            }
        }
        return false;
    }

    public boolean hasCallbacks(Runnable r) {
        if (r == null) return false;
        synchronized (pending) {
            for (Pending p : pending) {
                if (!p.matchWhat && p.body == r) return true;
            }
        }
        return false;
    }

    private boolean enqueueMessage(final Message msg, long delayMillis) {
        Runnable body = new Runnable() {
            @Override
            public void run() {
                dispatch(msg);
            }
        };
        schedule(body, delayMillis, msg.what, true, msg.obj);
        return true;
    }

    private void dispatch(Message msg) {
        try {
            if (msg.callback != null) {
                msg.callback.run();
            } else if (callback != null && callback.handleMessage(msg)) {
                return;
            } else {
                handleMessage(msg);
            }
        } catch (Throwable t) {
            System.err.println("[meow-handler] dispatch failed: " + t);
            t.printStackTrace(System.err);
        }
    }

    private void schedule(Runnable body, long delayMillis, int what, boolean matchWhat, Object token) {
        synchronized (pending) {
            final Pending p = new Pending();
            p.body = body;
            p.what = what;
            p.matchWhat = matchWhat;
            p.token = token;
            pending.add(p);
            p.future = EXEC.schedule(new Runnable() {
                @Override
                public void run() {
                    synchronized (pending) {
                        if (!pending.remove(p)) return;
                    }
                    try {
                        p.body.run();
                    } catch (Throwable t) {
                        System.err.println("[meow-handler] task failed: " + t);
                        t.printStackTrace(System.err);
                    }
                }
            }, Math.max(0L, delayMillis), TimeUnit.MILLISECONDS);
        }
    }

    private void cancelLocked(int index, Pending p) {
        pending.remove(index);
        if (p.future != null) p.future.cancel(false);
    }
}
