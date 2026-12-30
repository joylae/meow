package com.meow.tv;

import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;

/**
 * TV 本机 KTV 房间的受限局域网桥。
 *
 * <p>为什么需要：TV 本机网关只绑 127.0.0.1（安全边界），手机不能直接连。
 * 开 KTV 房间时临时在局域网起一个只放行 `/ktv/remote` 与 `/api/ktv/*` 的
 * 反向代理，所有请求转给本机 9978；房间关闭立即停掉。
 * 不代理其它 API，不复用 MCP 9977 端口，不做公网暴露。
 */
public final class KtvLanBridge {

    private static final String TAG = "MeowKtvBridge";
    private static final int LOCAL_PORT = 9978;
    private static final int PORT_MIN = 19880;
    private static final int PORT_MAX = 19899;

    private static volatile ServerSocket server;
    private static volatile int boundPort = 0;
    private static volatile Thread acceptThread;

    private KtvLanBridge() {
    }

    public static synchronized String start() {
        try {
            if (server != null && !server.isClosed()) {
                String ip = pickLanIp();
                JSONObject o = infoJson(true, ip == null || ip.isEmpty() ? "无可用局域网地址" : "");
                if (ip != null && !ip.isEmpty() && boundPort > 0) {
                    o.put("baseUrl", "http://" + ip + ":" + boundPort);
                }
                return o.toString();
            }
            String ip = pickLanIp();
            ServerSocket ss = null;
            int chosen = 0;
            for (int p = PORT_MIN; p <= PORT_MAX; p++) {
                try {
                    ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress("0.0.0.0", p), 16);
                    chosen = p;
                    break;
                } catch (Exception ignored) {
                    try {
                        if (ss != null) ss.close();
                    } catch (Exception e2) {
                    }
                    ss = null;
                }
            }
            if (ss == null) return infoJson(false, "没有可用端口").toString();
            server = ss;
            boundPort = chosen;
            final ServerSocket listening = ss;
            Thread t = new Thread(() -> acceptLoop(listening), "meow-ktv-lan");
            t.setDaemon(true);
            acceptThread = t;
            t.start();
            JSONObject out = infoJson(ip != null && !ip.isEmpty(), ip == null ? "无可用局域网地址" : "");
            if (ip != null && !ip.isEmpty()) out.put("baseUrl", "http://" + ip + ":" + chosen);
            Log.i(TAG, "KTV LAN bridge started on " + chosen + " ip=" + ip);
            return out.toString();
        } catch (Throwable t) {
            Log.w(TAG, "start failed: " + t);
            return infoJson(false, String.valueOf(t.getMessage())).toString();
        }
    }

    public static synchronized void stop() {
        ServerSocket s = server;
        server = null;
        boundPort = 0;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
        Thread t = acceptThread;
        acceptThread = null;
        if (t != null) t.interrupt();
        Log.i(TAG, "KTV LAN bridge stopped");
    }

    public static String info() {
        try {
            String ip = pickLanIp();
            JSONObject o = infoJson(server != null && !server.isClosed() && ip != null && !ip.isEmpty(), "");
            if (boundPort > 0 && ip != null && !ip.isEmpty()) o.put("baseUrl", "http://" + ip + ":" + boundPort);
            return o.toString();
        } catch (Throwable t) {
            return infoJson(false, String.valueOf(t.getMessage())).toString();
        }
    }

    private static JSONObject infoJson(boolean ok, String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", ok);
            if (boundPort > 0) o.put("port", boundPort);
            if (msg != null && !msg.isEmpty()) o.put("msg", msg);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static String pickLanIp() {
        try {
            String fallback = "";
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface ni : Collections.list(ifs)) {
                if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.ROOT);
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet")) continue;
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address)) continue;
                    if (addr.isLoopbackAddress() || addr.isLinkLocalAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null || ip.isEmpty()) continue;
                    if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) return ip;
                    if (fallback.isEmpty()) fallback = ip;
                }
            }
            return fallback;
        } catch (Throwable t) {
            return "";
        }
    }

    private static void acceptLoop(ServerSocket ss) {
        while (!ss.isClosed()) {
            try {
                Socket sock = ss.accept();
                Thread t = new Thread(() -> handle(sock), "meow-ktv-lan-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (ss.isClosed()) break;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void handle(Socket sock) {
        try {
            sock.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeText(out, 400, "application/json", "{\"ok\":false,\"msg\":\"bad request\"}");
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];
            int contentLen = 0;
            String contentType = "application/json; charset=utf-8";
            String ktvToken = "";
            String meowToken = "";
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c <= 0) continue;
                String k = line.substring(0, c).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(c + 1).trim();
                if (k.equals("content-length")) {
                    try {
                        contentLen = Math.max(0, Math.min(1024 * 1024, Integer.parseInt(v)));
                    } catch (Exception ignored) {
                    }
                } else if (k.equals("content-type")) {
                    contentType = v;
                } else if (k.equals("x-ktv-token")) {
                    ktvToken = v;
                } else if (k.equals("x-meow-token")) {
                    meowToken = v;
                }
            }
            byte[] body = new byte[0];
            if (contentLen > 0) {
                body = readN(in, contentLen);
            }
            if ("OPTIONS".equals(method)) {
                writeText(out, 204, "text/plain", "");
                return;
            }
            if (!allowedPath(target)) {
                writeText(out, 403, "application/json", "{\"ok\":false,\"msg\":\"ktv bridge: forbidden path\"}");
                return;
            }
            byte[] resp = proxy(method, target, contentType, ktvToken, meowToken, body);
            if (resp == null) {
                writeText(out, 502, "application/json", "{\"ok\":false,\"msg\":\"local gateway unreachable\"}");
                return;
            }
            out.write(resp);
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            try {
                sock.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean allowedPath(String target) {
        if (target == null) return false;
        String path = target;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        if (path.equals("/ktv/remote")) return true;
        if (path.startsWith("/api/ktv/")) return true;
        return false;
    }

    private static byte[] proxy(String method, String target, String contentType,
                                String ktvToken, String meowToken, byte[] body) {
        HttpURLConnection c = null;
        try {
            URL url = new URL("http://127.0.0.1:" + LOCAL_PORT + target);
            c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(3000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json, text/html;q=0.9, */*;q=0.5");
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", contentType);
            }
            if (!ktvToken.isEmpty()) c.setRequestProperty("X-Ktv-Token", ktvToken);
            if (!meowToken.isEmpty()) c.setRequestProperty("X-Meow-Token", meowToken);
            if (body.length > 0) {
                c.getOutputStream().write(body);
            }
            int code = c.getResponseCode();
            InputStream ris = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (ris != null) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = ris.read(buf)) > 0) bo.write(buf, 0, n);
                ris.close();
            }
            byte[] data = bo.toByteArray();
            String respType = c.getContentType();
            if (respType == null || respType.isEmpty()) respType = "application/json; charset=utf-8";
            String head = "HTTP/1.1 " + code + " " + statusText(code) + "\r\n"
                    + "Content-Type: " + respType + "\r\n"
                    + "Content-Length: " + data.length + "\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            byte[] hb = head.getBytes(StandardCharsets.UTF_8);
            byte[] all = new byte[hb.length + data.length];
            System.arraycopy(hb, 0, all, 0, hb.length);
            System.arraycopy(data, 0, all, hb.length, data.length);
            return all;
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String statusText(int code) {
        if (code == 200) return "OK";
        if (code == 204) return "No Content";
        if (code == 400) return "Bad Request";
        if (code == 401) return "Unauthorized";
        if (code == 403) return "Forbidden";
        if (code == 404) return "Not Found";
        if (code == 405) return "Method Not Allowed";
        if (code == 500) return "Internal Server Error";
        return "OK";
    }

    private static void writeText(OutputStream out, int code, String type, String text) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + statusText(code) + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int ch;
        while ((ch = in.read()) >= 0) {
            if (ch == '\n') break;
            if (ch != '\r') b.write(ch);
            if (b.size() > 16384) break;
        }
        if (ch < 0 && b.size() == 0) return null;
        return b.toString(StandardCharsets.UTF_8.name());
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) break;
            off += r;
        }
        if (off == n) return buf;
        byte[] out = new byte[off];
        System.arraycopy(buf, 0, out, 0, off);
        return out;
    }
}