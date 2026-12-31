import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;

import java.util.List;
import java.util.Collections;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * issue #1 回归自测：android.os.Looper / Handler / Context 桩方法齐全且语义正确，
 * 避免 TVBox JAR spider 调用 Looper.myLooper() 等方法时抛 NoSuchMethodError。
 *
 * <p>仓库没有 JUnit，这里用 main + 退出码（与 DexSanitizeSelfTest 同风格）。
 * 运行（在 server/host 下，先编译宿主与测试）：
 * <pre>
 * javac -encoding UTF-8 -cp classes -d .tmp/selftest-classes test-fixtures/LooperStubSelfTest.java
 * java -Dfile.encoding=UTF-8 -cp "classes:.tmp/selftest-classes:libs/*" LooperStubSelfTest
 * </pre>
 */
public final class LooperStubSelfTest {

    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        // 1. Main Looper singleton identity and thread binding
        Looper main1 = Looper.getMainLooper();
        Looper main2 = Looper.getMainLooper();
        check("getMainLooper non-null", main1 != null);
        check("getMainLooper singleton identity", main1 == main2);
        check("main looper thread non-null", main1 != null && main1.getThread() != null);

        // 2. Context / Activity / Application getMainLooper()
        Context ctx = new Context();
        Activity act = new Activity();
        Application app = new Application();
        check("Context.getMainLooper returns singleton", ctx.getMainLooper() == main1);
        check("Activity.getMainLooper inherits singleton", act.getMainLooper() == main1);
        check("Application.getMainLooper inherits singleton", app.getMainLooper() == main1);

        // 3. Worker thread: myLooper() before/after prepare(), idempotency, isCurrentThread(), loop/quit no-op
        AtomicReference<Throwable> workerErr = new AtomicReference<>();
        AtomicReference<Looper> workerLooperRef = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                check("worker myLooper null before prepare", Looper.myLooper() == null);
                check("main looper isCurrentThread false on worker", !main1.isCurrentThread());

                // Unprepared thread Handler fallbacks
                Handler hDefault = new Handler();
                Handler hNull = new Handler((Looper) null);
                Handler hMyNull = new Handler(Looper.myLooper());
                check("unprepared Handler() falls back to main looper", hDefault.getLooper() == main1);
                check("Handler(null) falls back to main looper", hNull.getLooper() == main1);
                check("Handler(myLooper=null) falls back to main looper", hMyNull.getLooper() == main1);

                Looper.prepare();
                Looper prepared1 = Looper.myLooper();
                check("worker myLooper non-null after prepare", prepared1 != null);
                check("worker looper distinct from main", prepared1 != main1);
                check("worker looper getThread matches current", prepared1 != null && prepared1.getThread() == Thread.currentThread());
                check("worker looper isCurrentThread true", prepared1 != null && prepared1.isCurrentThread());

                // Idempotent prepare()
                Looper.prepare();
                Looper prepared2 = Looper.myLooper();
                check("prepare() idempotent preserves instance", prepared1 == prepared2);

                // Prepared thread Handler() binds current thread's looper
                Handler hPrepared = new Handler();
                check("prepared Handler() uses myLooper", hPrepared.getLooper() == prepared1);

                // Non-blocking loop() / quit() / quitSafely()
                Looper.loop();
                if (prepared1 != null) {
                    prepared1.quit();
                    prepared1.quitSafely();
                }
                workerLooperRef.set(prepared1);
            } catch (Throwable t) {
                workerErr.set(t);
            }
        }, "looper-selftest-worker");
        worker.start();
        worker.join(5000);
        check("worker thread finished without error", !worker.isAlive() && workerErr.get() == null);
        if (workerErr.get() != null) {
            workerErr.get().printStackTrace(System.err);
        }

        // Cross-thread check on worker's Looper and Handler(customLooper)
        Looper workerLooper = workerLooperRef.get();
        check("worker looper isCurrentThread false on main thread", workerLooper != null && !workerLooper.isCurrentThread());
        Handler customHandler = new Handler(workerLooper);
        check("Handler(customLooper) preserves looper", customHandler.getLooper() == workerLooper);

        // 4. prepareMainLooper() binding and idempotency on a fresh thread
        AtomicReference<Throwable> mainPrepErr = new AtomicReference<>();
        Thread mainPrepWorker = new Thread(() -> {
            try {
                check("fresh thread myLooper null before prepareMainLooper", Looper.myLooper() == null);
                Looper.prepareMainLooper();
                check("prepareMainLooper binds MAIN_LOOPER", Looper.myLooper() == main1);
                Looper.prepareMainLooper();
                check("prepareMainLooper idempotent", Looper.myLooper() == main1);
            } catch (Throwable t) {
                mainPrepErr.set(t);
            }
        }, "looper-selftest-mainprep");
        mainPrepWorker.start();
        mainPrepWorker.join(5000);
        check("mainPrep worker finished without error", !mainPrepWorker.isAlive() && mainPrepErr.get() == null);
        if (mainPrepErr.get() != null) {
            mainPrepErr.get().printStackTrace(System.err);
        }

        // 5. Handler async posting overloads
        Handler h = new Handler(main1);
        CountDownLatch latch = new CountDownLatch(5);
        check("post returns true", h.post(latch::countDown));
        check("postDelayed returns true", h.postDelayed(latch::countDown, 1L));
        check("postAtFrontOfQueue returns true", h.postAtFrontOfQueue(latch::countDown));
        check("postAtTime(r, uptime) returns true", h.postAtTime(latch::countDown, 1L));
        check("postAtTime(r, token, uptime) returns true", h.postAtTime(latch::countDown, "tok", 1L));
        check("sendMessage returns true", h.sendMessage(Message.obtain()));
        check("sendEmptyMessage returns true", h.sendEmptyMessage(0));
        check("all posted runnables executed", latch.await(5, TimeUnit.SECONDS));

        // 6. 消息 what/args 保留、Callback/handleMessage 分发、延迟与 remove 语义
        check("SystemClock.uptimeMillis exists", SystemClock.uptimeMillis() > 0);
        final List<Message> delivered = Collections.synchronizedList(new ArrayList<Message>());
        final CountDownLatch msgLatch = new CountDownLatch(2);
        Handler cb = new Handler(main1, new Handler.Callback() {
            @Override
            public boolean handleMessage(Message msg) {
                delivered.add(Message.obtain(msg));
                msgLatch.countDown();
                return true;
            }
        });
        long t0 = SystemClock.uptimeMillis();
        cb.sendEmptyMessageDelayed(7, 80L);
        Message argMsg = Message.obtain(cb, 9, 1, 2, "payload");
        cb.sendMessageDelayed(argMsg, 20L);
        cb.sendEmptyMessageDelayed(55, 180L);
        cb.removeMessages(55);
        check("removeMessages cancels pending what", !cb.hasMessages(55));
        check("delayed messages delivered", msgLatch.await(3, TimeUnit.SECONDS));
        boolean saw7 = false, saw9 = false, saw55 = false;
        Thread.sleep(220L);
        synchronized (delivered) {
            for (Message m : delivered) {
                if (m.what == 7) saw7 = true;
                if (m.what == 9 && m.arg1 == 1 && m.arg2 == 2 && "payload".equals(m.obj)) saw9 = true;
                if (m.what == 55) saw55 = true;
            }
        }
        check("sendEmptyMessageDelayed keeps what", saw7);
        check("Message.obtain args/obj preserved", saw9);
        check("removeMessages prevents delivery", !saw55);
        check("delayed post waits requested time", SystemClock.uptimeMillis() - t0 >= 70L);

        final AtomicInteger ran = new AtomicInteger();
        cb.postDelayed(new Runnable() { public void run() { ran.incrementAndGet(); } }, 80L);
        Thread.sleep(25L);
        check("postDelayed does not run immediately", ran.get() == 0);
        check("postDelayed runs later", cb.postDelayed(new Runnable() { public void run() {} }, 1L));
        Thread.sleep(120L);
        check("postDelayed task executed once", ran.get() == 1);

        Bundle b = new Bundle();
        b.putString("k", "v");
        check("Bundle.getString default overload", "v".equals(b.getString("k", "d")) && "d".equals(b.getString("miss", "d")));

        if (failed > 0) {
            System.err.println("LooperStubSelfTest FAILED: " + failed);
            System.exit(1);
        }
        System.out.println("LooperStubSelfTest OK");
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            failed++;
            System.err.println("FAIL: " + name);
        } else {
            System.out.println("ok: " + name);
        }
    }
}
