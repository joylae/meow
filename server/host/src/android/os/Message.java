package android.os;

/**
 * JVM 宿主的 Message 桩：字段、obtain 重载、sendToTarget 与数据 Bundle
 * 对齐 Android 常用 API，避免外部 spider 调 obtain(h, what, arg1, arg2, obj)
 * 或 getData() 时抛 NoSuchMethodError。
 */
public class Message {
    public int what;
    public int arg1;
    public int arg2;
    public Object obj;
    public Runnable callback;
    public Handler target;
    /** 目标投递时刻（SystemClock.uptimeMillis 基准）；0 表示立即。 */
    public long when;

    private Bundle data;

    public Message() {
    }

    public static Message obtain() {
        return new Message();
    }

    public static Message obtain(Message orig) {
        Message m = new Message();
        if (orig != null) {
            m.what = orig.what;
            m.arg1 = orig.arg1;
            m.arg2 = orig.arg2;
            m.obj = orig.obj;
            m.callback = orig.callback;
            m.target = orig.target;
            m.when = orig.when;
            m.data = orig.data;
        }
        return m;
    }

    public static Message obtain(Handler h) {
        Message m = new Message();
        m.target = h;
        return m;
    }

    public static Message obtain(Handler h, int what) {
        return obtain(h, what, 0, 0, null);
    }

    public static Message obtain(Handler h, int what, Object obj) {
        Message m = new Message();
        m.target = h;
        m.what = what;
        m.obj = obj;
        return m;
    }

    public static Message obtain(Handler h, int what, int arg1, int arg2) {
        return obtain(h, what, arg1, arg2, null);
    }

    public static Message obtain(Handler h, int what, int arg1, int arg2, Object obj) {
        Message m = new Message();
        m.target = h;
        m.what = what;
        m.arg1 = arg1;
        m.arg2 = arg2;
        m.obj = obj;
        return m;
    }

    public void sendToTarget() {
        if (target != null) target.sendMessage(this);
    }

    public void setData(Bundle data) {
        this.data = data;
    }

    public Bundle getData() {
        if (data == null) data = new Bundle();
        return data;
    }

    public Bundle peekData() {
        return data;
    }

    public void recycle() {
        what = 0;
        arg1 = 0;
        arg2 = 0;
        obj = null;
        callback = null;
        target = null;
        when = 0L;
        data = null;
    }
}
