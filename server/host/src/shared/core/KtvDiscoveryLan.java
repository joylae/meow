package core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 局域网 KTV 房间发现（SSDP）。
 *
 * <p>TV / 宿主在开房期间广播 {@code urn:meow:device:Ktv:1}；移动端通过本机后端调用
 * {@code /api/ktv/discover} 即可在应用内发现并一键连接房间，不需要再打开独立网页。
 * 发现只返回房间名、房间码与局域网基地址，不广播控制令牌；配对仍走房间码/一次性 pair。
 */
public final class KtvDiscoveryLan {
    private KtvDiscoveryLan() {
    }

    private static final String SSDP_ADDR = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String SERVICE = "urn:meow:device:Ktv:1";
    private static final int SEND_ROUNDS = 2;
    private static final long SEND_GAP_MS = 500;

    private static final class NicAddr {
        final InetAddress addr;
        final NetworkInterface nic;

        NicAddr(InetAddress addr, NetworkInterface nic) {
            this.addr = addr;
            this.nic = nic;
        }
    }

    public static JSONArray discover(int timeoutMs) {
        int budget = timeoutMs <= 0 ? 2500 : Math.max(800, Math.min(6000, timeoutMs));
        JSONArray out = new JSONArray();
        List<NicAddr> nics = localIpv4();
        List<MulticastSocket> socks = new ArrayList<MulticastSocket>();
        List<Thread> readers = new ArrayList<Thread>();
        final Map<String, String> locations = Collections.synchronizedMap(new LinkedHashMap<String, String>());
        final long deadline = System.currentTimeMillis() + budget;
        try {
            if (nics.isEmpty()) {
                MulticastSocket s = open(null);
                if (s != null) socks.add(s);
            } else {
                for (NicAddr n : nics) {
                    MulticastSocket s = open(n);
                    if (s != null) socks.add(s);
                }
            }
            for (final MulticastSocket s : socks) {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        receiveLoop(s, locations, deadline);
                    }
                }, "ktv-discovery-rx");
                t.setDaemon(true);
                t.start();
                readers.add(t);
            }
            final byte[] msg = msearch().getBytes(StandardCharsets.UTF_8);
            for (int round = 0; round < SEND_ROUNDS && System.currentTimeMillis() < deadline; round++) {
                for (MulticastSocket s : socks) {
                    try {
                        s.send(new DatagramPacket(msg, msg.length,
                                InetAddress.getByName(SSDP_ADDR), SSDP_PORT));
                    } catch (Exception ignored) {
                    }
                }
                sleep(SEND_GAP_MS);
            }
            long left;
            while ((left = deadline - System.currentTimeMillis()) > 0) {
                sleep(Math.min(left, 150));
            }
        } catch (Exception e) {
            System.out.println("[ktv] discover failed: " + e.getMessage());
        } finally {
            for (MulticastSocket s : socks) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
            for (Thread t : readers) {
                try {
                    t.join(250);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        Map<String, JSONObject> byKey = new LinkedHashMap<String, JSONObject>();
        for (Map.Entry<String, String> e : new ArrayList<Map.Entry<String, String>>(locations.entrySet())) {
            JSONObject room = describe(e.getKey());
            if (room == null) continue;
            String key = room.optString("roomId", "") + "@" + room.optString("host", "");
            if (!byKey.containsKey(key)) byKey.put(key, room);
        }
        for (JSONObject room : byKey.values()) out.put(room);
        return out;
    }

    private static void receiveLoop(MulticastSocket sock, Map<String, String> locations, long deadline) {
        byte[] buf = new byte[4096];
        while (System.currentTimeMillis() < deadline) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                sock.receive(p);
                String text = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                if (!text.startsWith("HTTP/")) continue;
                String loc = header(text, "location");
                if (loc.isEmpty()) continue;
                String st = header(text, "st");
                if (!st.isEmpty() && !st.contains(SERVICE) && !st.contains("ssdp:all")) continue;
                synchronized (locations) {
                    if (!locations.containsKey(loc)) locations.put(loc, p.getAddress().getHostAddress());
                }
            } catch (SocketTimeoutException ignored) {
            } catch (Exception e) {
                return;
            }
        }
    }

    private static JSONObject describe(String location) {
        try {
            String json = httpGet(location, 1200);
            if (json.isEmpty()) return null;
            JSONObject o = new JSONObject(json);
            if (!o.optBoolean("ok", true)) return null;
            String roomId = o.optString("roomId", "");
            if (roomId.isEmpty()) return null;
            URL u = new URL(location);
            String base = o.optString("baseUrl", "");
            if (base.isEmpty()) {
                int port = u.getPort() > 0 ? u.getPort() : 80;
                base = u.getProtocol() + "://" + u.getHost() + ":" + port;
            }
            JSONObject r = new JSONObject();
            r.put("roomId", roomId);
            r.put("name", o.optString("roomName", o.optString("name", "Meow KTV 房间")));
            r.put("roomName", o.optString("roomName", o.optString("name", "Meow KTV 房间")));
            r.put("code", o.optString("code", ""));
            r.put("base", base);
            r.put("host", u.getHost());
            r.put("udn", o.optString("udn", ""));
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    private static List<NicAddr> localIpv4() {
        List<NicAddr> out = new ArrayList<NicAddr>();
        try {
            List<NetworkInterface> ifs = CastLan.interfaces();
            for (NetworkInterface ni : ifs) {
                if (ni == null) continue;
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Exception ignored) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address)) continue;
                    if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress()) continue;
                    out.add(new NicAddr(a, ni));
                }
            }
        } catch (Exception e) {
            System.out.println("[ktv] enumerate nics failed: " + e.getMessage());
        }
        return out;
    }

    private static MulticastSocket open(NicAddr n) {
        try {
            MulticastSocket s = n == null
                    ? new MulticastSocket()
                    : new MulticastSocket(new InetSocketAddress(n.addr, 0));
            s.setSoTimeout(300);
            s.setTimeToLive(2);
            if (n != null) {
                try {
                    s.setNetworkInterface(n.nic);
                } catch (Exception ignored) {
                }
            }
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    private static String msearch() {
        return "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: " + SSDP_ADDR + ":" + SSDP_PORT + "\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: 1\r\n"
                + "ST: " + SERVICE + "\r\n"
                + "\r\n";
    }

    private static String header(String text, String name) {
        for (String line : text.split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) {
                return line.substring(c + 1).trim();
            }
        }
        return "";
    }

    private static String httpGet(String url, int timeoutMs) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("Accept", "application/json");
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0 && bo.size() < 65536) bo.write(buf, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}