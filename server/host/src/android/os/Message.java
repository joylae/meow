package android.os;

/**
 * JVM 宿主的最小 Message 桩：部分 TVBox spider 会调
 * Handler.sendMessage(Message.obtain()) / sendEmptyMessage(int)。
 * 只需要字段与 obtain() 不抛 NoSuchMethodError；不实现消息队列语义。
 */
public class Message {
    public int what;
    public int arg1;
    public int arg2;
    public Object obj;
    public Runnable callback;
    public Handler target;

    public static Message obtain() {
        return new Message();
    }

    public static Message obtain(Handler h) {
        Message m = new Message();
        m.target = h;
        return m;
    }

    public static Message obtain(Handler h, int what) {
        Message m = obtain(h);
        m.what = what;
        return m;
    }
}
