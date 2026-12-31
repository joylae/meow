package android.net;
public class Uri {
  private String raw = "";
  public static Uri parse(String s) { Uri u = new Uri(); u.raw = s == null ? "" : s; return u; }
  /** 社区 spider 用它拼搜索词（JavDb 等）。等价于 URLEncoder 但空格要转 %20。 */
  public static String encode(String s) {
    if (s == null) return null;
    try {
      return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
    } catch (Throwable t) {
      return s;
    }
  }
  public String getQueryParameter(String k) { return null; }
  /*
   * 2026-12-01 补：Xunlei8 等磁力源在 detail 里调
   * Uri.parse(url).getScheme()，stub 缺这个方法直接
   * NoSuchMethodError（OECT 日志实测）。返回值按原始串解析，
   * 不依赖 java.net.URI（畸形 URL 会抛）。
   */
  public String getScheme() {
    int i = raw.indexOf(':');
    return i > 0 ? raw.substring(0, i) : null;
  }
  public String getHost() { return null; }
  public String getPath() { return null; }
  public String getLastPathSegment() {
    String p = raw;
    int q = p.indexOf('?');
    if (q >= 0) p = p.substring(0, q);
    int h = p.indexOf('#');
    if (h >= 0) p = p.substring(0, h);
    while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
    int i = p.lastIndexOf('/');
    String seg = i >= 0 ? p.substring(i + 1) : p;
    return seg.isEmpty() ? null : seg;
  }
  public java.util.List<String> getPathSegments() {
    java.util.List<String> out = new java.util.ArrayList<>();
    String p = raw;
    int q = p.indexOf('?');
    if (q >= 0) p = p.substring(0, q);
    for (String s : p.split("/")) if (!s.isEmpty()) out.add(s);
    return out;
  }
  public String toString() { return raw; }
  public static class Builder { public Builder scheme(String s){return this;} public Builder authority(String s){return this;} public Builder path(String s){return this;} public Builder appendQueryParameter(String k,String v){return this;} public Uri build(){return new Uri();} }
}
