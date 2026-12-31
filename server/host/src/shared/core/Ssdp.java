package core;

import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SSDP 公共底座：投屏发现、KTV 房间发现与接收端回应都走这里。
 *
 * <p>以前 {@code Cast}、{@code KtvDiscoveryLan}、{@code CastReceiver} 和 TV 壳的
 * {@code KtvLanBridge} 各自抄了一份 M-SEARCH / 多网卡收发 / 头解析；修一处漏一处。
 * 这里只负责 SSDP 协议本身，设备语义由调用方解析 LOCATION / ST 决定。
 */
public final class Ssdp {

    public static final String ADDR = "239.255.255.250";
    public static final int PORT = 1900;

    /** 发两轮 M-SEARCH：单轮会漏掉慢设备（实测电视刚唤醒时首轮常不回）。 */
    private static final int SEND_ROUNDS = 2;

    private Ssdp() {
    }

    /** 一条 SSDP 响应。 */
    public static final class Hit {
        public String location = "";
        public String host = "";
        public String localAddr = "";
        public String st = "";
    }

    /** 单条 M-SEARCH 报文。 */
    public static String msearch(String st, int mx) {
        return "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: " + ADDR + ":" + PORT + "\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: " + Math.max(1, mx) + "\r\n"
                + "ST: " + st + "\r\n"
                + "\r\n";
    }

    /** 解析 SSDP/HTTP 文本里的头字段（大小写不敏感），不存在返回空串。 */
    public static String header(String text, String name) {
        if (text == null) return "";
        for (String line : text.split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) {
                return line.substring(c + 1).trim();
            }
        }
        return "";
    }

    private static final class NicAddr {
        final InetAddress addr;
        final NetworkInterface nic;

        NicAddr(InetAddress addr, NetworkInterface nic) {
            this.addr = addr;
            this.nic = nic;
        }
    }

    private static List<NicAddr> localIpv4() {
        List<NicAddr> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : CastLan.interfaces()) {
                if (ni == null) continue;
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Exception ignored) {
                    continue;
                }
                java.util.Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address)) continue;
                    if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress()) continue;
                    out.add(new NicAddr(a, ni));
                }
            }
        } catch (Exception e) {
            System.out.println("[ssdp] enumerate nics failed: " + e.getMessage());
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
                    // 有的虚拟网卡不允许设置出口；绑定地址已经足够
                }
            }
            return s;
        } catch (Exception e) {
            System.out.println("[ssdp] open nic failed: " + e.getMessage());
            return null;
        }
    }

    /**
     * 多网卡发送 M-SEARCH 并收集响应（按 LOCATION 去重）。
     *
     * @param sts       要查询的 ST 列表，每轮对每张网卡各发一条
     * @param timeoutMs 总收集时长
     * @param gapMs     两轮之间的间隔
     */
    public static List<Hit> search(String[] sts, int timeoutMs, long gapMs) {
        final int budget = timeoutMs <= 0 ? 2500 : timeoutMs;
        final long gap = Math.max(50, gapMs);
        final List<NicAddr> nics = localIpv4();
        final List<MulticastSocket> socks = new ArrayList<>();
        final List<Thread> readers = new ArrayList<>();
        final Map<String, Hit> seen = Collections.synchronizedMap(new LinkedHashMap<String, Hit>());
        final long deadline = System.currentTimeMillis() + budget;

        try {
            if (nics.isEmpty()) {
                MulticastSocket s = open(null);
                if (s != null) socks.add(s);
            } else {
                for (NicAddr nic : nics) {
                    MulticastSocket s = open(nic);
                    if (s != null) socks.add(s);
                }
            }
            for (final MulticastSocket s : socks) {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        receiveLoop(s, seen, deadline);
                    }
                }, "ssdp-rx");
                t.setDaemon(true);
                t.start();
                readers.add(t);
            }

            final List<byte[]> msgs = new ArrayList<>();
            for (String st : sts) {
                if (st == null || st.isEmpty()) continue;
                msgs.add(msearch(st, 2).getBytes(StandardCharsets.UTF_8));
            }
            final InetAddress group = InetAddress.getByName(ADDR);
            for (int round = 0; round < SEND_ROUNDS && System.currentTimeMillis() < deadline; round++) {
                for (MulticastSocket s : socks) {
                    for (byte[] msg : msgs) {
                        try {
                            s.send(new DatagramPacket(msg, msg.length, group, PORT));
                        } catch (Exception ignored) {
                            // 单张网卡发不出去不影响其他网卡
                        }
                    }
                }
                sleep(gap);
            }
            long left;
            while ((left = deadline - System.currentTimeMillis()) > 0) {
                sleep(Math.min(left, 200));
            }
        } catch (Exception e) {
            System.out.println("[ssdp] search failed: " + e.getMessage());
        } finally {
            for (MulticastSocket s : socks) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
            for (Thread t : readers) {
                try {
                    t.join(300);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        return new ArrayList<>(seen.values());
    }

    private static void receiveLoop(MulticastSocket sock, Map<String, Hit> seen, long deadline) {
        byte[] buf = new byte[4096];
        while (System.currentTimeMillis() < deadline) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                sock.receive(p);
                String text = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                String loc = header(text, "location");
                if (loc.isEmpty() || seen.containsKey(loc)) continue;
                Hit h = new Hit();
                h.location = loc;
                h.host = p.getAddress().getHostAddress();
                h.localAddr = sock.getLocalAddress() == null ? "" : sock.getLocalAddress().getHostAddress();
                h.st = header(text, "st");
                seen.put(loc, h);
            } catch (SocketTimeoutException ignored) {
                // 继续等 deadline
            } catch (Exception e) {
                // socket 被主线程关掉时会抛，正常退出
                return;
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(Math.max(1, ms));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------ 接收端回应

    /** 收到 M-SEARCH 后返回完整响应文本（含空行）；返回 null 表示忽略这条请求。 */
    public interface Handler {
        String respond(String message, InetAddress from, int fromPort);
    }

    /**
     * SSDP 接收端回应线程：绑定 1900、多网卡 join 多播组、收到 M-SEARCH 后回调
     * {@link Handler} 并回包。Android 的 MulticastLock 由调用方在 start/stop 外层管理。
     */
    public static final class Responder {
        private final String name;
        private final Handler handler;
        private volatile boolean running;
        private volatile MulticastSocket socket;
        private Thread thread;

        public Responder(String name, Handler handler) {
            this.name = name == null ? "ssdp-responder" : name;
            this.handler = handler;
        }

        public synchronized void start() {
            if (thread != null) return;
            running = true;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, name);
            t.setDaemon(true);
            thread = t;
            t.start();
        }

        public synchronized void stop() {
            running = false;
            MulticastSocket s = socket;
            socket = null;
            if (s != null) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
            thread = null;
        }

        private void loop() {
            MulticastSocket sock = null;
            try {
                // 先 unbound 再 setReuseAddress，避免和系统 SSDP 服务抢端口直接失败
                sock = new MulticastSocket(null);
                sock.setReuseAddress(true);
                sock.bind(new InetSocketAddress(PORT));
                sock.setSoTimeout(800);
                InetSocketAddress group = new InetSocketAddress(ADDR, PORT);
                List<NetworkInterface> nics = CastLan.interfaces();
                boolean joined = false;
                if (nics.isEmpty()) {
                    try {
                        sock.joinGroup(group, null);
                        joined = true;
                    } catch (Exception ignored) {
                    }
                } else {
                    for (NetworkInterface ni : nics) {
                        if (ni == null) continue;
                        try {
                            sock.joinGroup(group, ni);
                            joined = true;
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (!joined) {
                    try {
                        sock.joinGroup(group, null);
                    } catch (Exception ignored) {
                    }
                }
                socket = sock;
                byte[] buf = new byte[2048];
                while (running && !sock.isClosed()) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        sock.receive(p);
                    } catch (SocketTimeoutException te) {
                        continue;
                    } catch (Exception e) {
                        if (!running || sock.isClosed()) break;
                        continue;
                    }
                    String msg = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                    String resp;
                    try {
                        resp = handler.respond(msg, p.getAddress(), p.getPort());
                    } catch (Exception e) {
                        continue;
                    }
                    if (resp == null || resp.isEmpty()) continue;
                    byte[] out = resp.getBytes(StandardCharsets.UTF_8);
                    try {
                        sock.send(new DatagramPacket(out, out.length, p.getAddress(), p.getPort()));
                    } catch (Exception ignored) {
                    }
                }
            } catch (Throwable t) {
                if (running) System.out.println("[ssdp] responder " + name + " failed: " + t);
            } finally {
                if (sock != null) {
                    try {
                        sock.close();
                    } catch (Exception ignored) {
                    }
                }
                if (socket == sock) socket = null;
                running = false;
            }
        }
    }
}
