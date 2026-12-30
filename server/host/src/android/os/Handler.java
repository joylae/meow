package android.os;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** JVM 宿主的最小 Handler：post 走异步单线程，避免与初始化代码互相递归。 */
public class Handler {
  private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
    Thread t = new Thread(r, "meow-handler");
    t.setDaemon(true);
    return t;
  });
  private final Looper looper;

  public Handler() {
    Looper current = Looper.myLooper();
    this.looper = current != null ? current : Looper.getMainLooper();
  }

  public Handler(Looper looper) {
    this.looper = looper != null ? looper : Looper.getMainLooper();
  }

  public Looper getLooper() {
    return looper;
  }

  /**
   * post 仍走全局 meow-handler 单线程，不按 looper 线程投递：外部 spider 若依赖
   * post 在构造 Handler 的线程执行，行为与真 Android 不同——桩只保证方法存在不炸。
   */
  public boolean post(Runnable r){ if (r != null) EXEC.execute(r); return true; }
  public boolean postDelayed(Runnable r,long d){ return post(r); }
  public boolean postAtFrontOfQueue(Runnable r){ return post(r); }
  public boolean postAtTime(Runnable r, long uptimeMillis){ return post(r); }
  public boolean postAtTime(Runnable r, Object token, long uptimeMillis){ return post(r); }
  public boolean sendMessage(Message msg) {
    if (msg == null) return false;
    if (msg.callback != null) return post(msg.callback);
    return true;
  }
  public boolean sendEmptyMessage(int what) { return sendMessage(Message.obtain()); }
  public void removeCallbacks(Runnable r){}
  public void removeCallbacksAndMessages(Object token){}
}
