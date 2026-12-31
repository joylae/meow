# -*- coding: utf-8 -*-
"""base.spider 桩：welfare-js 里的 Spider 都继承它。

真实客户端由 vbox 壳提供；这里补齐脚本实际会调用到的方法：
  - getProxyUrl / localProxy / getCache / setCache / delCache
  - fetch / post / get（实测 baopianku、juhe 等大量使用，返回 requests.Response）
  - session / headers（脚本直接读写这两个属性）
"""

import json
import requests

DEFAULT_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")


class Spider(object):
    host = ""

    def __init__(self, *args, **kwargs):
        self.host = ""
        self._vbox_effective_hosts = []
        self.session = requests.Session()
        self.headers = {"User-Agent": DEFAULT_UA}

    def init(self, extend=""):
        """TVBox Python Spider 公共初始化。

        大量社区脚本在自身 init 里先 `super().init(extend)`，并由宿主从
        extend / defaultHosts 注入候选域名池。以前这里没有 init，异常被
        pyrt 吞掉后脚本的 host/headers/session 初始化整段跳过，表现为
        `'Spider' object has no attribute 'host'` 或全站空列表。
        """
        hosts = []
        direct = ""
        if isinstance(extend, dict):
            val = extend
        elif isinstance(extend, (list, tuple)):
            val = {"hosts": list(extend)}
        else:
            s = str(extend or "").strip()
            val = None
            if s.startswith("{") or s.startswith("["):
                try:
                    val = json.loads(s)
                except Exception:
                    val = None
            if val is None and s.startswith(("http://", "https://")):
                direct = s.rstrip("/")
        if isinstance(val, dict):
            for k in ("host", "siteUrl", "url", "api"):
                v = val.get(k)
                if isinstance(v, str) and v.startswith(("http://", "https://")):
                    direct = v.rstrip("/")
                    break
            for k in ("hosts", "defaultHosts", "hostList", "host_list"):
                v = val.get(k)
                if isinstance(v, (list, tuple)):
                    hosts.extend(str(x).strip().rstrip("/") for x in v
                                 if str(x).strip().startswith(("http://", "https://")))
        elif isinstance(val, list):
            hosts.extend(str(x).strip().rstrip("/") for x in val
                         if str(x).strip().startswith(("http://", "https://")))
        if direct and direct not in hosts:
            hosts.insert(0, direct)
        if not hosts:
            for k in ("defaultHosts", "DEFAULT_HOSTS", "HOSTS"):
                v = getattr(self.__class__, k, None) or getattr(self, k, None)
                if isinstance(v, (list, tuple)):
                    hosts.extend(str(x).strip().rstrip("/") for x in v
                                 if str(x).strip().startswith(("http://", "https://")))
                    break
        self._vbox_effective_hosts = hosts
        if not getattr(self, "host", ""):
            if direct:
                self.host = direct
            elif hosts:
                self.host = hosts[0]
        # 子类可能定义 __init__ 却未调用 super()，这里补齐常用属性
        if getattr(self, "__dict__", None) is not None:
            if "_headers" not in self.__dict__ and "headers" in self.__dict__:
                self.__dict__["_headers"] = self.headers
        return True

    # 不少脚本的 Spider 定义了 __init__ 却没调 super()，直接 self.session 会 AttributeError
    # （实测 91dashen）。用惰性属性兜住，两种写法都能跑。
    @property
    def session(self):
        s = self.__dict__.get("_session")
        if s is None:
            s = requests.Session()
            self.__dict__["_session"] = s
        return s

    @session.setter
    def session(self, value):
        self.__dict__["_session"] = value

    @property
    def headers(self):
        h = self.__dict__.get("_headers")
        if h is None:
            h = {"User-Agent": DEFAULT_UA}
            self.__dict__["_headers"] = h
        return h

    @headers.setter
    def headers(self, value):
        self.__dict__["_headers"] = value

    # ---------- 客户端能力 ----------
    def getProxyUrl(self, *args, **kwargs):
        # 图片代理前缀。返回空串 = 图片走原始 URL。
        return ""

    def localProxy(self, param):
        return None

    def getCache(self, key):
        return None

    def setCache(self, key, value, expires=0):
        return True

    def delCache(self, key):
        return True

    def isVideoFormat(self, url):
        return False

    def manualVideoCheck(self):
        return False

    def getName(self):
        return self.__class__.__name__

    def destroy(self):
        pass

    # ---------- HTTP 快捷方法 ----------
    def _headers(self, headers):
        h = dict(getattr(self, "headers", None) or {"User-Agent": DEFAULT_UA})
        if headers:
            h.update(headers)
        return h

    def fetch(self, url=None, headers=None, timeout=15, verify=False, **kwargs):
        return self.session.get(url, headers=self._headers(headers),
                                timeout=timeout, verify=verify, **kwargs)

    def get(self, url=None, headers=None, timeout=15, verify=False, **kwargs):
        return self.fetch(url, headers=headers, timeout=timeout, verify=verify, **kwargs)

    def post(self, url=None, data=None, json=None, headers=None, timeout=15,
             verify=False, **kwargs):
        return self.session.post(url, data=data, json=json,
                                 headers=self._headers(headers),
                                 timeout=timeout, verify=verify, **kwargs)

    def put(self, url=None, data=None, headers=None, timeout=15, verify=False, **kwargs):
        return self.session.put(url, data=data, headers=self._headers(headers),
                                timeout=timeout, verify=verify, **kwargs)

    def head(self, url=None, headers=None, timeout=15, verify=False, **kwargs):
        return self.session.head(url, headers=self._headers(headers),
                                 timeout=timeout, verify=verify, **kwargs)

    def delete(self, url=None, headers=None, timeout=15, verify=False, **kwargs):
        return self.session.delete(url, headers=self._headers(headers),
                                   timeout=timeout, verify=verify, **kwargs)
