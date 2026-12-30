import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
                Handler hNull = new Handler(null);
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
