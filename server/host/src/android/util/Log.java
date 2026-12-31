package android.util;

/** JVM 宿主日志桩：补齐常用带 Throwable 的重载与堆栈格式化入口。 */
public class Log {
  public static int v(String t, String m) { return 0; }
  public static int v(String t, String m, Throwable x) { return 0; }
  public static int d(String t, String m) { System.err.println("D/"+t+": "+m); return 0; }
  public static int d(String t, String m, Throwable x) { System.err.println("D/"+t+": "+m); if (x != null) x.printStackTrace(); return 0; }
  public static int i(String t, String m) { System.err.println("I/"+t+": "+m); return 0; }
  public static int i(String t, String m, Throwable x) { System.err.println("I/"+t+": "+m); if (x != null) x.printStackTrace(); return 0; }
  public static int w(String t, String m) { System.err.println("W/"+t+": "+m); return 0; }
  public static int w(String t, String m, Throwable x) { System.err.println("W/"+t+": "+m); if (x != null) x.printStackTrace(); return 0; }
  public static int w(String t, Throwable x) { System.err.println("W/"+t+": "+x); if (x != null) x.printStackTrace(); return 0; }
  public static int e(String t, String m) { System.err.println("E/"+t+": "+m); return 0; }
  public static int e(String t, String m, Throwable x) { System.err.println("E/"+t+": "+m); if (x != null) x.printStackTrace(); return 0; }
  public static int wtf(String t, String m) { System.err.println("WTF/"+t+": "+m); return 0; }
  public static int wtf(String t, String m, Throwable x) { System.err.println("WTF/"+t+": "+m); if (x != null) x.printStackTrace(); return 0; }
  public static String getStackTraceString(Throwable t) {
    if (t == null) return "";
    java.io.StringWriter sw = new java.io.StringWriter();
    t.printStackTrace(new java.io.PrintWriter(sw));
    return sw.toString();
  }
  public static boolean isLoggable(String t, int level) { return false; }
}
