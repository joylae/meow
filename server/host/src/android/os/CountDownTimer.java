package android.os;

public abstract class CountDownTimer {
    private volatile boolean cancelled;
    private Thread worker;

    public CountDownTimer(long millisInFuture, long countDownInterval) {
    }

    public final synchronized CountDownTimer start() {
        cancelled = false;
        if (worker != null && worker.isAlive()) worker.interrupt();
        worker = new Thread(() -> {
            if (!cancelled) {
                try {
                    onTick(0);
                } catch (Throwable ignored) {
                }
            }
            if (!cancelled) {
                try {
                    onFinish();
                } catch (Throwable ignored) {
                }
            }
        }, "meow-countdown");
        worker.setDaemon(true);
        worker.start();
        return this;
    }

    public final void cancel() {
        cancelled = true;
        if (worker != null) worker.interrupt();
    }

    public abstract void onTick(long millisUntilFinished);

    public abstract void onFinish();
}
