#!/usr/bin/env python3
"""音响插件冒烟：DLNA 音频投送 + LAN 流令牌 + 小爱未登录兜底。

起一个本机假 DLNA MediaRenderer（SSDP 回应 + 描述 XML + AVTransport/RenderingControl），
再用真实 ApiServer 走一遍：
  /api/speaker/providers → discover → 加本地曲目 → scan → speaker/play →
  检查 AVTransport 收到 audioItem.musicTrack DIDL 与可拉取的 LAN 流 →
  LAN 流带 ct 200 / 错 ct 403 → 音量/暂停/seek/状态 → 小爱未登录返回。

不访问小米云端，不依赖真实音响。
前置：server/host/classes 已编译（cd server/host && build.bat）。
用法：python smoke/speaker_smoke.py [--keep]
"""
import argparse
import json
import os
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
HOST = ROOT / "server" / "host"
DATA = ROOT / "tmp" / "2026-12-31-speaker-smoke"
DESC = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>Meow Fake Speaker</friendlyName>
    <UDN>uuid:meow-fake-speaker-0001</UDN>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <controlURL>/avt</controlURL>
        <eventSubURL>/avt/event</eventSubURL>
        <SCPDURL>/avt.xml</SCPDURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
        <controlURL>/cm</controlURL>
        <eventSubURL>/cm/event</eventSubURL>
        <SCPDURL>/cm.xml</SCPDURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <controlURL>/rc</controlURL>
        <eventSubURL>/rc/event</eventSubURL>
        <SCPDURL>/rc.xml</SCPDURL>
      </service>
    </serviceList>
  </device>
</root>"""


def free_port() -> int:
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def lan_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("223.5.5.5", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def http(url: str, data=None, timeout: int = 12):
    body = None
    method = "GET"
    if data is not None:
        body = json.dumps(data, ensure_ascii=False).encode()
        method = "POST"
    req = urllib.request.Request(
        url, data=body, method=method, headers={"Content-Type": "application/json"}
    )
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8"))


def http_raw(url: str, headers=None, timeout: int = 8):
    req = urllib.request.Request(url, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read(), r.headers.get("Content-Type", "")
    except urllib.error.HTTPError as e:
        return e.code, e.read(), e.headers.get("Content-Type", "")


def wait_health(port: int, seconds: int = 30) -> bool:
    for _ in range(seconds * 2):
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/health", timeout=1) as r:
                if r.status == 200:
                    return True
        except Exception:
            pass
        time.sleep(0.5)
    return False


class FakeRenderer:
    def __init__(self, ip: str):
        self.ip = ip
        self.http_port = free_port()
        self.events = []
        self.lock = threading.Lock()
        self.stop_evt = threading.Event()
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                if self.path.startswith("/desc.xml"):
                    data = DESC.encode()
                    self.send_response(200)
                    self.send_header("Content-Type", "text/xml; charset=utf-8")
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                    return
                self.send_response(404)
                self.end_headers()

            def do_POST(self):
                n = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(n).decode("utf-8", "replace")
                action = self.headers.get("SOAPACTION", "").strip('"').split("#")[-1]
                with outer.lock:
                    outer.events.append({"path": self.path, "action": action, "body": body})
                inner = ""
                svc = "AVTransport"
                if action == "GetTransportInfo":
                    inner = (
                        "<CurrentTransportState>PLAYING</CurrentTransportState>"
                        "<CurrentTransportStatus>OK</CurrentTransportStatus>"
                        "<CurrentSpeed>1</CurrentSpeed>"
                    )
                elif action == "GetPositionInfo":
                    inner = (
                        "<Track>1</Track><TrackDuration>00:00:05</TrackDuration>"
                        "<TrackURI></TrackURI><RelTime>00:00:02</RelTime><AbsTime>00:00:02</AbsTime>"
                    )
                elif action == "GetVolume":
                    svc = "RenderingControl"
                    inner = "<CurrentVolume>42</CurrentVolume>"
                elif action in ("SetVolume", "GetVolume"):
                    svc = "RenderingControl"
                resp = (
                    '<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">'
                    f'<s:Body><u:{action}Response xmlns:u="urn:schemas-upnp-org:service:{svc}:1">{inner}'
                    f"</u:{action}Response></s:Body></s:Envelope>"
                ).encode()
                self.send_response(200)
                self.send_header("Content-Type", 'text/xml; charset="utf-8"')
                self.send_header("Content-Length", str(len(resp)))
                self.end_headers()
                self.wfile.write(resp)

        self.http = ThreadingHTTPServer(("0.0.0.0", self.http_port), Handler)
        self.http_thread = threading.Thread(target=self.http.serve_forever, daemon=True)
        self.http_thread.start()
        self.udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        self.udp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            self.udp.bind(("", 1900))
        except OSError:
            self.udp.bind((self.ip, 1900))
        mreq = struct.pack("4sl", socket.inet_aton("239.255.255.250"), socket.INADDR_ANY)
        try:
            self.udp.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
        except OSError:
            pass
        self.udp.settimeout(0.3)
        self.udp_thread = threading.Thread(target=self.udp_loop, daemon=True)
        self.udp_thread.start()

    def location(self) -> str:
        return f"http://{self.ip}:{self.http_port}/desc.xml"

    def udp_loop(self):
        while not self.stop_evt.is_set():
            try:
                data, addr = self.udp.recvfrom(2048)
            except socket.timeout:
                continue
            except OSError:
                break
            text = data.decode("utf-8", "replace")
            if not text.startswith("M-SEARCH"):
                continue
            if "MediaRenderer" not in text:
                continue
            st = "urn:schemas-upnp-org:device:MediaRenderer:1"
            reply = (
                "HTTP/1.1 200 OK\r\n"
                "CACHE-CONTROL: max-age=1800\r\n"
                "EXT:\r\n"
                f"LOCATION: {self.location()}\r\n"
                "SERVER: MeowFake/1.0 UPnP/1.0\r\n"
                f"ST: {st}\r\n"
                f"USN: uuid:meow-fake-speaker-0001::{st}\r\n\r\n"
            ).encode()
            try:
                self.udp.sendto(reply, addr)
            except OSError:
                pass

    def close(self):
        self.stop_evt.set()
        try:
            self.udp.close()
        except Exception:
            pass
        try:
            self.http.shutdown()
            self.http.server_close()
        except Exception:
            pass

    def get_events(self, action=None):
        with self.lock:
            return [e for e in self.events if action is None or e["action"] == action]


class FakeSpeakerPlugin:
    """模拟外置音响插件（Meow sidecar 协议），验证 plugin:<provider> 的发现/推流/控制转发。"""

    def __init__(self):
        self.events = []
        self.lock = threading.Lock()
        outer = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, obj, code=200):
                raw = json.dumps(obj, ensure_ascii=False).encode()
                self.send_response(code)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                if self.path.startswith("/health"):
                    self._send({"ok": True, "providers": ["tmall"]})
                elif self.path.startswith("/providers"):
                    self._send({"ok": True, "providers": [{
                        "id": "tmall", "name": "天猫精灵（测试插件）", "available": True,
                        "description": "冒烟测试用外置插件",
                    }]})
                elif self.path.startswith("/discover"):
                    self._send({"ok": True, "devices": [{
                        "id": "tmall-001", "name": "客厅天猫精灵", "provider": "tmall",
                        "canVolume": True, "online": True,
                    }]})
                else:
                    self._send({"ok": False, "msg": "not found"}, 404)

            def do_POST(self):
                n = int(self.headers.get("Content-Length") or 0)
                body = json.loads(self.rfile.read(n).decode() or "{}")
                with outer.lock:
                    outer.events.append({"path": self.path, "body": body})
                if self.path == "/play":
                    ok = bool(body.get("streamUrl")) and "ct=" in body.get("streamUrl", "")
                    self._send({"ok": ok, "msg": "" if ok else "missing streamUrl"})
                elif self.path == "/control":
                    self._send({"ok": True, "state": "playing"})
                elif self.path == "/status":
                    self._send({"ok": True, "state": "playing", "position": 1, "duration": 10})
                else:
                    self._send({"ok": False, "msg": "not found"}, 404)

        self.http = ThreadingHTTPServer(("127.0.0.1", 0), H)
        self.port = self.http.server_address[1]
        self.thread = threading.Thread(target=self.http.serve_forever, daemon=True)
        self.thread.start()

    @property
    def url(self):
        return f"http://127.0.0.1:{self.port}"

    def close(self):
        try:
            self.http.shutdown()
            self.http.server_close()
        except Exception:
            pass


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--keep", action="store_true")
    args = ap.parse_args()

    classes = HOST / "classes"
    if not classes.is_dir():
        print("classes 不存在，先编译：cd server/host && build.bat", file=sys.stderr)
        return 2

    shutil.rmtree(DATA, ignore_errors=True)
    DATA.mkdir(parents=True, exist_ok=True)
    music_dir = DATA / "music"
    music_dir.mkdir(parents=True, exist_ok=True)
    # 只需可被 /api/music/stream 读出的文件；这里用 1KB 假 mp3 校验流与令牌
    dummy = (b"ID3" + b"\x00" * 64 + bytes(range(256)) * 4)
    (music_dir / "smoke-song.mp3").write_bytes(dummy)
    # 可选：有 ffmpeg 时生成一个 1 秒 WAV，用于验证「兼容转码 MP3」链路。
    ffmpeg_bin = shutil.which("ffmpeg")
    has_wav = False
    if ffmpeg_bin:
        subprocess.run(
            [ffmpeg_bin, "-y", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=1",
             "-c:a", "pcm_s16le", str(music_dir / "smoke-tone.wav")],
            timeout=30, check=False,
        )
        has_wav = (music_dir / "smoke-tone.wav").is_file() and (music_dir / "smoke-tone.wav").stat().st_size > 1000

    ip = lan_ip()
    fake = FakeRenderer(ip)
    fake_plugin = FakeSpeakerPlugin()
    port = free_port()
    cp = os.pathsep.join([str(classes), str(HOST / "libs" / "*")])
    env = os.environ.copy()
    env["MEOW_SPEAKER_RUNTIME"] = fake_plugin.url
    proc = subprocess.Popen(
        ["java", "-Dfile.encoding=UTF-8", "-cp", cp, "ApiServer", f"--port={port}", f"--data-dir={DATA}"],
        cwd=str(HOST),
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    ok = False
    try:
        if not wait_health(port):
            print("后端未起来", file=sys.stderr)
            return 1
        base = f"http://127.0.0.1:{port}"

        # 1) providers
        pv = http(base + "/api/speaker/providers")
        assert pv.get("ok") is True, pv
        ids = [p.get("id") for p in pv.get("providers", [])]
        assert "local" in ids and "dlna" in ids and "xiaomi" in ids, pv
        assert pv["xiaomi"].get("loggedIn") is False, pv

        # 2) 小爱未登录时 devices 必须给出 needLogin
        xd = http(base + "/api/speaker/xiaomi/devices")
        assert xd.get("ok") is False and xd.get("needLogin") is True, xd

        # 3) 本地曲目入库
        src = http(base + "/api/music/sources", {"path": str(music_dir), "name": "SpeakerSmoke"})
        assert src.get("ok") is True, src
        scan = http(base + "/api/music/scan", {})
        assert scan.get("ok") is True and scan.get("tracks", 0) >= 1, scan
        tracks = http(base + "/api/music/tracks?pageSize=20").get("items", [])
        track = next((t for t in tracks if t.get("title") == "smoke-song" or t.get("title") == "smoke-song"), None)
        if track is None:
            track = tracks[0]
        assert track and track.get("id"), tracks

        # 4) 发现假 DLNA 音响
        disc = http(base + "/api/speaker/discover?timeout=1600")
        assert disc.get("ok") is True, disc
        devs = [d for d in disc.get("devices", []) if d.get("provider") == "dlna" and d.get("udn") == "uuid:meow-fake-speaker-0001"]
        assert devs, f"没发现假 DLNA 设备: {disc}"
        dev = devs[0]
        assert dev.get("canVolume") is True and dev.get("controlUrl"), dev

        # 5) 推音频：必须带 audioItem.musicTrack + audio/mpeg + LAN 流地址
        pr = http(base + "/api/speaker/play", {"device": dev, "track": track})
        assert pr.get("ok") is True, pr
        assert pr.get("mime") == "audio/mpeg", pr
        seturi = fake.get_events("SetAVTransportURI")
        assert seturi, fake.events
        body = seturi[-1]["body"]
        assert "object.item.audioItem.musicTrack" in body, body
        assert "audio/mpeg" in body, body
        assert "videoItem" not in body and "video/*" not in body, body
        assert fake.get_events("Play"), fake.events
        import html
        import re
        unescaped = html.unescape(body)
        m = re.search(r"<res[^>]*>(http://[^<]+)</res>", unescaped)
        assert m, unescaped
        stream_url = html.unescape(m.group(1))
        assert stream_url.startswith("http://") and "/api/music/stream" in stream_url and "ct=" in stream_url, stream_url

        # 6) LAN 流：带 ct 能拉到字节，去掉 ct / 错 ct 必须 403
        code, data, ctype = http_raw(stream_url)
        assert code == 200 and data == dummy, (code, len(data), ctype)
        plain = stream_url.split("&ct=")[0]
        code2, _, _ = http_raw(plain)
        assert code2 == 403, f"无令牌竟然访问到音频流: {code2}"
        bad = stream_url.split("&ct=")[0] + "&ct=wrong-token"
        code3, _, _ = http_raw(bad)
        assert code3 == 403, f"错令牌竟然访问到音频流: {code3}"

        # 7) 控制链路：暂停 / 状态 / seek / 音量 / 恢复 / 停止
        ct = http(base + "/api/speaker/control", {"device": dev, "action": "pause"})
        assert ct.get("ok") is True, ct
        st = http(base + "/api/speaker/control", {"device": dev, "action": "status"})
        assert st.get("ok") is True and st.get("state") == "playing", st
        assert st.get("position") == 2 and st.get("duration") == 5, st
        sk = http(base + "/api/speaker/control", {"device": dev, "action": "seek", "seconds": 3})
        assert sk.get("ok") is True, sk
        assert fake.get_events("Seek"), fake.events
        vl = http(base + "/api/speaker/control", {"device": dev, "action": "volume", "volume": 55})
        assert vl.get("ok") is True and vl.get("volume") == 55, vl
        gv = http(base + "/api/speaker/control", {"device": dev, "action": "getVolume"})
        assert gv.get("ok") is True and gv.get("volume") == 42, gv
        rs = http(base + "/api/speaker/control", {"device": dev, "action": "resume"})
        assert rs.get("ok") is True, rs
        sp = http(base + "/api/speaker/control", {"device": dev, "action": "stop"})
        assert sp.get("ok") is True, sp
        actions = [e["action"] for e in fake.get_events()]
        for need in ("SetAVTransportURI", "Play", "Pause", "GetTransportInfo", "GetPositionInfo", "Seek", "SetVolume", "GetVolume", "Stop"):
            assert need in actions, f"缺 SOAP 动作 {need}: {actions}"

        # 8) 小爱状态 / 诊断
        xs = http(base + "/api/speaker/xiaomi/status")
        assert xs.get("ok") is True and xs.get("loggedIn") is False, xs
        dg = http(base + "/api/speaker/diag")
        assert dg.get("ok") is True, dg

        # 9) 小爱语音指令接口：状态 / 前端心跳 / 事件队列 / 开关 / 缺设备 TTS 兜底
        vs = http(base + "/api/speaker/voice/status")
        assert vs.get("ok") is True and vs.get("enabled") is True and vs.get("loggedIn") is False, vs
        vh = http(base + "/api/speaker/voice/state", {
            "outputProvider": "xiaomi", "outputDeviceId": "fake-dev", "outputName": "客厅小爱",
            "hasTrack": True, "playing": True, "title": "smoke-song", "artist": "", "queueLen": 1, "positionMs": 1200,
        })
        assert vh.get("ok") is True, vh
        vs2 = http(base + "/api/speaker/voice/status")
        assert vs2.get("frontendActive") is True, vs2
        ve = http(base + "/api/speaker/voice/events")
        assert ve.get("ok") is True and ve.get("events") == [], ve
        vc = http(base + "/api/speaker/voice/config", {"enabled": False})
        assert vc.get("enabled") is False, vc
        vc2 = http(base + "/api/speaker/voice/config", {"enabled": True})
        assert vc2.get("enabled") is True, vc2
        vt = http(base + "/api/speaker/voice/speak", {"device": {}, "text": "测试"})
        assert vt.get("ok") is False and vt.get("msg"), vt
        va = http(base + "/api/speaker/voice/ack", {"id": 999, "ok": True, "result": "noop"})
        assert va.get("ok") is True, va

        # 10) 外置音响插件（Meow sidecar 协议：policy/env → speakerRuntime）
        pv2 = http(base + "/api/speaker/providers")
        plugin_providers = [p for p in pv2.get("providers", []) if p.get("id") == "plugin:tmall"]
        assert plugin_providers and plugin_providers[0].get("plugin") is True, pv2
        disc2 = http(base + "/api/speaker/discover?timeout=1200")
        pdevs = [d for d in disc2.get("devices", []) if d.get("provider") == "plugin:tmall"]
        assert pdevs and pdevs[0].get("name") == "客厅天猫精灵", disc2
        pdev = pdevs[0]
        pplay = http(base + "/api/speaker/play", {"device": pdev, "track": track})
        assert pplay.get("ok") is True, pplay
        with fake_plugin.lock:
            plays = [e for e in fake_plugin.events if e["path"] == "/play"]
        assert plays, fake_plugin.events
        fwd = plays[-1]["body"]
        assert fwd["device"].get("provider") == "tmall", fwd
        assert fwd.get("mime") == "audio/mpeg" and "/api/music/stream" in fwd.get("streamUrl", "") and "ct=" in fwd.get("streamUrl", ""), fwd
        pctl = http(base + "/api/speaker/control", {"device": pdev, "action": "pause"})
        assert pctl.get("ok") is True and pctl.get("state") == "playing", pctl
        pst = http(base + "/api/speaker/status", {"device": pdev})
        assert pst.get("ok") is True and pst.get("duration") == 10, pst

        # 11) 局域网地址覆盖 / 音频格式配置 / 诊断
        cfg0 = http(base + "/api/speaker/config")
        assert cfg0.get("ok") is True and cfg0.get("audioMode") == "auto", cfg0
        cfg1 = http(base + "/api/speaker/config", {"lanIp": "127.0.0.1"})
        assert cfg1.get("configuredIp") == "127.0.0.1" and cfg1.get("effectiveIp") == "127.0.0.1", cfg1
        cfg2 = http(base + "/api/speaker/config", {"lanIp": ""})
        assert not cfg2.get("configuredIp"), cfg2
        cfg3 = http(base + "/api/speaker/config", {"audioMode": "mp3"})
        assert cfg3.get("audioMode") == "mp3", cfg3
        cfg4 = http(base + "/api/speaker/config", {"audioMode": "auto"})
        assert cfg4.get("audioMode") == "auto", cfg4
        dg2 = http(base + "/api/speaker/diag")
        assert dg2.get("ok") is True and dg2.get("speakerPlugins", {}).get("configured") is True, dg2

        # 12) 兼容转码 MP3（仅本地非 MP3 曲目；有 ffmpeg 才跑）
        if has_wav and shutil.which(ffmpeg_bin or "ffmpeg"):
            all_items = http(base + "/api/music/tracks?pageSize=20").get("items", [])
            wav = next((t for t in all_items if t.get("title") == "smoke-tone"), None)
            assert wav is not None, all_items
            http(base + "/api/speaker/config", {"audioMode": "mp3"})
            try:
                mp = http(base + "/api/speaker/play", {"device": dev, "track": wav})
                assert mp.get("ok") is True and mp.get("mime") == "audio/mpeg", mp
                body2 = html.unescape(fake.get_events("SetAVTransportURI")[-1]["body"])
                m2 = re.search(r"<res[^>]*>(http://[^<]+)</res>", body2)
                assert m2, body2
                mp3_url = html.unescape(m2.group(1))
                assert "/api/speaker/audio" in mp3_url and "ct=" in mp3_url, mp3_url
                code4, data4, ctype4 = http_raw(mp3_url)
                assert code4 == 200 and len(data4) > 1000 and ("mpeg" in (ctype4 or "").lower()), (code4, len(data4), ctype4)
                assert data4[:3] == b"ID3" or (len(data4) > 1 and data4[0] == 0xFF and (data4[1] & 0xE0) == 0xE0), data4[:8]
            finally:
                http(base + "/api/speaker/config", {"audioMode": "auto"})

        ok = True
        print("PASS speaker_smoke")
        return 0
    finally:
        fake.close()
        fake_plugin.close()
        proc.terminate()
        try:
            out, _ = proc.communicate(timeout=5)
        except Exception:
            proc.kill()
            out, _ = proc.communicate()
        if not ok:
            print("---- server log tail ----", file=sys.stderr)
            print("\n".join(out.splitlines()[-40:]), file=sys.stderr)
        elif not args.keep:
            shutil.rmtree(DATA, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
