"""局域网手机网页遥控器后端（通过 Mac mini ADB 控制索尼 Android TV）。"""

from __future__ import annotations

import concurrent.futures
import os
import re
import shutil
import socket
import subprocess
import threading
import time
from pathlib import Path
from typing import Any

DEFAULT_TV_MAC = os.environ.get("TVBOX_REMOTE_TV_MAC", "64:ff:0a:51:04:95").strip().lower()
DEFAULT_TV_PORT = 5555
DEFAULT_IP_CONFIG_PATH = Path(__file__).resolve().parent / "tv_remote_ip.txt"
_IPV4_RE = re.compile(r"^(?:\d{1,3}\.){3}\d{1,3}$")

# 严格白名单：只允许发送预定义的 Android KeyEvent，绝不拼接任意 shell 命令
KEY_MAP: dict[str, int] = {
    "up": 19,
    "down": 20,
    "left": 21,
    "right": 22,
    "ok": 23,
    "center": 23,
    "back": 4,
    "home": 3,
    "menu": 82,
    "play_pause": 85,
    "vol_up": 24,
    "vol_down": 25,
    "mute": 164,
    "power": 26,
    "input": 178,
    "red": 183,
    "green": 184,
    "yellow": 185,
    "blue": 186,
    "enter": 66,
    "del": 67,
    "1": 8,
    "2": 9,
    "3": 10,
    "4": 11,
    "5": 12,
    "6": 13,
    "7": 14,
}

APP_PACKAGES: dict[str, tuple[str, str]] = {
    "tvbox": ("com.tvbox.app", "TVBox"),
    "netease": ("com.netease.cloudmusic.tv", "网易云音乐"),
    "bili": ("com.xiaodianshi.tv.yst", "B站"),
    "settings": ("com.android.tv.settings", "电视设置"),
}

_ARP_LINE_RE = re.compile(r"\((\d+\.\d+\.\d+\.\d+)\)\s+at\s+([0-9a-fA-F:]+)")


def normalize_mac(mac: str) -> str:
    parts = [p.zfill(2).lower() for p in mac.strip().split(":") if p]
    return ":".join(parts) if len(parts) == 6 else mac.strip().lower()


class TvRemoteController:
    """管理 Mac mini 到索尼电视的纯 Python ADB 连接（adb-shell），自动应对 DHCP 换 IP。"""

    def __init__(
        self,
        tv_mac: str = DEFAULT_TV_MAC,
        adb_bin: str | None = None,
        ip_config_path: Path = DEFAULT_IP_CONFIG_PATH,
    ) -> None:
        self.tv_mac = normalize_mac(tv_mac)
        self.adb_bin = adb_bin or shutil.which("adb") or "/opt/homebrew/bin/adb"
        self.ip_config_path = ip_config_path
        self._lock = threading.Lock()
        self._configured_ip: str = self._load_configured_ip()
        self._tv_ip: str = self._configured_ip
        self._device: Any = None
        self._connected: bool = False
        self._last_error: str = ""
        self._last_check: float = 0.0
        self._idle_timer: threading.Timer | None = None
        self._idle_timeout_s: float = 120.0

    def _load_configured_ip(self) -> str:
        try:
            raw = self.ip_config_path.read_text(encoding="utf-8").strip()
            return raw if _IPV4_RE.match(raw) else ""
        except Exception:
            return ""

    def set_configured_ip(self, raw_ip: str) -> dict[str, Any]:
        cleaned = raw_ip.strip()
        if cleaned and not _IPV4_RE.match(cleaned):
            raise ValueError("请输入合法的 IPv4 地址（例如 192.168.1.11），或留空恢复自动扫描")
        with self._lock:
            self._configured_ip = cleaned
            self._tv_ip = cleaned
            self._close_device()
            try:
                if cleaned:
                    self.ip_config_path.write_text(cleaned + "\n", encoding="utf-8")
                elif self.ip_config_path.exists():
                    self.ip_config_path.unlink()
            except Exception:
                pass
        return self.status(force_reconnect=True)

    def _run(self, args: list[str], timeout: float = 4.0) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            args,
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )

    def _load_signer(self) -> list[Any]:
        from adb_shell.auth.sign_pythonrsa import PythonRSASigner

        key_path = os.path.expanduser("~/.android/adbkey")
        pub_path = os.path.expanduser("~/.android/adbkey.pub")
        if os.path.exists(key_path) and os.path.exists(pub_path):
            with open(key_path, "r", encoding="utf-8") as f:
                priv = f.read()
            with open(pub_path, "r", encoding="utf-8") as f:
                pub = f.read()
            return [PythonRSASigner(pub, priv)]
        return []

    def _find_ip_in_arp(self) -> str:
        try:
            res = self._run(["/usr/sbin/arp", "-an"], timeout=3.0)
        except Exception:
            return ""
        for line in res.stdout.splitlines():
            m = _ARP_LINE_RE.search(line)
            if m and normalize_mac(m.group(2)) == self.tv_mac:
                return m.group(1)
        return ""

    def _discover_tv_ip(self) -> str:
        # 1. 先尝试通过 arp 精确匹配 MAC（部分 macOS 后台进程 arp 可能返回空）
        ip = self._find_ip_in_arp()
        if ip:
            return ip
        # 2. 纯 Python 并发探测局域网 5555（ADB）端口，约 0.35s 即可找到电视最新 DHCP IP
        subnet = os.environ.get("TVBOX_REMOTE_SUBNET", "192.168.1").strip().rstrip(".")

        def _probe_adb(host_num: int) -> str:
            candidate = f"{subnet}.{host_num}"
            sock: socket.socket | None = None
            try:
                sock = socket.create_connection((candidate, DEFAULT_TV_PORT), timeout=0.35)
                return candidate
            except Exception:
                return ""
            finally:
                if sock is not None:
                    try:
                        sock.close()
                    except Exception:
                        pass

        with concurrent.futures.ThreadPoolExecutor(max_workers=40) as pool:
            for found in pool.map(_probe_adb, range(2, 42)):
                if found:
                    return found
        return ""

    def _cancel_idle_timer(self) -> None:
        if self._idle_timer is not None:
            self._idle_timer.cancel()
            self._idle_timer = None

    def _schedule_idle_close(self) -> None:
        self._cancel_idle_timer()
        timer = threading.Timer(self._idle_timeout_s, self._idle_close)
        timer.daemon = True
        self._idle_timer = timer
        timer.start()

    def _idle_close(self) -> None:
        with self._lock:
            if self._device is not None and (time.monotonic() - self._last_check >= self._idle_timeout_s - 1.0):
                self._close_device()

    def _close_device(self) -> None:
        self._cancel_idle_timer()
        if self._device is not None:
            try:
                self._device.close()
            except Exception:
                pass
            self._device = None
        self._connected = False

    def _connect_ip(self, ip: str) -> bool:
        from adb_shell.adb_device import AdbDeviceTcp

        self._close_device()
        try:
            dev = AdbDeviceTcp(ip, DEFAULT_TV_PORT, default_transport_timeout_s=4.0)
            dev.connect(rsa_keys=self._load_signer(), auth_timeout_s=5.0)
            self._device = dev
            self._tv_ip = ip
            self._connected = True
            self._last_error = ""
            self._last_check = time.monotonic()
            self._schedule_idle_close()
            return True
        except Exception as exc:
            self._close_device()
            self._last_error = f"{ip}: {exc}"
            return False

    def _ensure_device(self, force: bool = False) -> Any:
        if not force and self._connected and self._device is not None and self._device.available:
            return self._device
        ip = self._configured_ip or (self._tv_ip if (not force and self._tv_ip) else self._discover_tv_ip())
        if not ip:
            self._close_device()
            self._last_error = "局域网未找到电视（可能已断电或不在同一网段）"
            raise RuntimeError(self._last_error)
        if self._connect_ip(ip):
            return self._device
        fresh_ip = self._discover_tv_ip()
        if fresh_ip and fresh_ip != ip and self._connect_ip(fresh_ip):
            return self._device
        raise RuntimeError(self._last_error or f"无法连接电视 {ip}")

    def _shell(self, command: str) -> str:
        with self._lock:
            dev = self._ensure_device(force=False)
            try:
                out = dev.shell(command, timeout_s=5.0)
                self._last_check = time.monotonic()
                self._schedule_idle_close()
                return str(out or "")
            except Exception:
                dev = self._ensure_device(force=True)
                out = dev.shell(command, timeout_s=5.0)
                self._last_check = time.monotonic()
                self._schedule_idle_close()
                return str(out or "")

    def status(self, force_reconnect: bool = False) -> dict[str, Any]:
        with self._lock:
            try:
                self._ensure_device(force=force_reconnect)
            except RuntimeError:
                pass
        return {
            "connected": self._connected,
            "ip": self._tv_ip,
            "configuredIp": self._configured_ip,
            "idleTimeoutSeconds": int(self._idle_timeout_s),
            "mac": self.tv_mac,
            "error": self._last_error,
            "apps": [{"id": k, "name": v[1]} for k, v in APP_PACKAGES.items()],
        }

    def send_key(self, key_name: str, long_press: bool = False) -> dict[str, Any]:
        code = KEY_MAP.get(key_name.strip().lower())
        if code is None:
            raise ValueError(f"不支持的按键：{key_name}")
        cmd = f"input keyevent --longpress {code}" if long_press else f"input keyevent {code}"
        self._shell(cmd)
        return {"ok": True, "key": key_name, "code": code, "longPress": long_press, "ip": self._tv_ip}

    def launch_app(self, app_id: str) -> dict[str, Any]:
        entry = APP_PACKAGES.get(app_id.strip().lower())
        if entry is None:
            raise ValueError(f"不支持的应用：{app_id}")
        package, name = entry
        if app_id == "settings":
            self._shell("am start -a android.settings.SETTINGS")
        else:
            out = self._shell(f"monkey -p {package} -c android.intent.category.LEANBACK_LAUNCHER 1")
            if "No activities found" in out:
                self._shell(f"monkey -p {package} -c android.intent.category.LAUNCHER 1")
        return {"ok": True, "app": app_id, "name": name, "ip": self._tv_ip}

    def send_text(self, text_value: str) -> dict[str, Any]:
        cleaned = text_value.strip()
        if not cleaned:
            raise ValueError("请输入要发送的内容")
        if len(cleaned) > 200:
            raise ValueError("文本过长（最多 200 字符）")
        escaped = cleaned.replace("\\", "\\\\").replace(" ", "%s")
        for ch in ('"', "'", "&", "|", ";", "<", ">", "(", ")", "$", "`", "!", "?", "*"):
            escaped = escaped.replace(ch, "\\" + ch)
        self._shell(f"input text {escaped}")
        return {"ok": True, "ip": self._tv_ip}


REMOTE_HTML = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover" />
<meta name="apple-mobile-web-app-capable" content="yes" />
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent" />
<meta name="apple-mobile-web-app-title" content="电视遥控器" />
<title>电视遥控器</title>
<style>
  :root {
    --bg: #0c0f14;
    --card: #161b24;
    --card-hi: #1f2633;
    --border: rgba(255,255,255,0.08);
    --text: #f3f6fb;
    --muted: #8b95a8;
    --accent: #3b82f6;
    --danger: #ef4444;
    --ok: #22c55e;
  }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; user-select: none; -webkit-user-select: none; }
  html, body {
    margin: 0; padding: 0; background: var(--bg); color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "PingFang SC", sans-serif;
    touch-action: manipulation; overscroll-behavior: none;
  }
  .wrap {
    max-width: 430px; margin: 0 auto;
    padding: calc(env(safe-area-inset-top) + 14px) 18px calc(env(safe-area-inset-bottom) + 20px);
    display: flex; flex-direction: column; gap: 16px;
  }
  .topbar {
    display: flex; align-items: center; justify-content: space-between;
    background: var(--card); border: 1px solid var(--border); border-radius: 16px; padding: 10px 14px;
  }
  .status { display: flex; align-items: center; gap: 8px; font-size: 13px; color: var(--muted); }
  .dot { width: 9px; height: 9px; border-radius: 50%; background: #64748b; flex-shrink: 0; }
  .dot.on { background: var(--ok); box-shadow: 0 0 8px rgba(34,197,94,0.6); }
  .dot.idle { background: #f59e0b; box-shadow: 0 0 6px rgba(245,158,11,0.5); }
  .dot.off { background: var(--danger); }
  .top-actions { display: flex; gap: 8px; }
  button {
    border: 1px solid var(--border); background: var(--card); color: var(--text);
    border-radius: 14px; font-size: 14px; font-weight: 600; cursor: pointer;
    transition: transform 0.08s ease, background 0.12s ease;
    display: flex; align-items: center; justify-content: center; gap: 6px;
  }
  button:active { transform: scale(0.93); background: var(--card-hi); }
  .mini-btn { padding: 7px 12px; font-size: 12px; border-radius: 10px; }
  .power-btn { color: #fca5a5; border-color: rgba(239,68,68,0.35); background: rgba(239,68,68,0.12); }
  .ic { width: 17px; height: 17px; display: inline-block; flex-shrink: 0; }
  .ic-sm { width: 14px; height: 14px; }
  .ic-lg { width: 22px; height: 22px; }
  .ic-app { width: 20px; height: 20px; }

  .apps { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }
  .app-btn { padding: 12px 6px; font-size: 13px; background: var(--card); }

  .dpad-area {
    display: flex; justify-content: center; align-items: center; padding: 6px 0;
  }
  .dpad {
    position: relative; width: 248px; height: 248px; border-radius: 50%;
    background: radial-gradient(circle at center, #1b2230 0%, #131822 72%);
    border: 1px solid var(--border);
    box-shadow: 0 12px 32px rgba(0,0,0,0.45), inset 0 1px 0 rgba(255,255,255,0.06);
  }
  .dir-btn {
    position: absolute; background: transparent; border: none; color: #cbd5e1;
    width: 78px; height: 64px; border-radius: 18px;
  }
  .dir-btn:active { background: rgba(255,255,255,0.08); color: #fff; }
  .dir-up { top: 8px; left: 50%; transform: translateX(-50%); }
  .dir-up:active { transform: translateX(-50%) scale(0.92); }
  .dir-down { bottom: 8px; left: 50%; transform: translateX(-50%); }
  .dir-down:active { transform: translateX(-50%) scale(0.92); }
  .dir-left { left: 8px; top: 50%; transform: translateY(-50%); width: 64px; height: 78px; }
  .dir-left:active { transform: translateY(-50%) scale(0.92); }
  .dir-right { right: 8px; top: 50%; transform: translateY(-50%); width: 64px; height: 78px; }
  .dir-right:active { transform: translateY(-50%) scale(0.92); }
  .ok-btn {
    position: absolute; top: 50%; left: 50%; transform: translate(-50%, -50%);
    width: 92px; height: 92px; border-radius: 50%; font-size: 18px; font-weight: 700;
    background: linear-gradient(180deg, #2a3447 0%, #1d2433 100%);
    border: 1px solid rgba(255,255,255,0.14);
    box-shadow: 0 6px 18px rgba(0,0,0,0.45);
  }
  .ok-btn:active { transform: translate(-50%, -50%) scale(0.93); background: var(--accent); }

  .row4 { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; }
  .row3 { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }
  .act-btn { height: 50px; font-size: 12.5px; padding: 0 6px; }
  .btn-red { color: #fca5a5; border-color: rgba(239,68,68,0.3); }
  .btn-green { color: #86efac; border-color: rgba(34,197,94,0.3); }

  .text-box {
    display: flex; gap: 8px; background: var(--card); border: 1px solid var(--border);
    border-radius: 14px; padding: 8px;
  }
  .text-box input {
    flex: 1; min-width: 0; background: transparent; border: none; outline: none;
    color: var(--text); font-size: 14px; padding: 6px 8px;
    user-select: text; -webkit-user-select: text;
  }
  .text-box button { padding: 8px 14px; border-radius: 10px; background: var(--accent); border: none; }

  .toast {
    position: fixed; bottom: calc(env(safe-area-inset-bottom) + 24px); left: 50%;
    transform: translateX(-50%); background: rgba(15,23,42,0.92); color: #fff;
    padding: 8px 16px; border-radius: 999px; font-size: 13px; border: 1px solid var(--border);
    opacity: 0; pointer-events: none; transition: opacity 0.2s ease;
  }
  .toast.show { opacity: 1; }
</style>
</head>
<body>
<div class="wrap">
  <div class="topbar">
    <div class="status">
      <span id="dot" class="dot"></span>
      <span id="statusText">连接中...</span>
    </div>
    <div class="top-actions">
      <button class="mini-btn" onclick="editIp()">IP</button>
      <button class="mini-btn" onclick="refreshStatus(true)">重连</button>
      <button class="mini-btn power-btn" onclick="confirmPower()">
        <svg class="ic ic-sm" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="M12 2v10"/><path d="M18.36 6.64a9 9 0 1 1-12.73 0"/></svg>
        电源
      </button>
    </div>
  </div>

  <div class="apps">
    <button class="app-btn" onclick="launchApp('tvbox')">
      <svg class="ic ic-app" viewBox="0 0 24 24" fill="none">
        <rect x="2" y="4" width="20" height="14" rx="3" fill="#3b82f6" fill-opacity="0.2" stroke="#60a5fa" stroke-width="1.8"/>
        <path d="M10 8.5l5 2.5-5 2.5v-5z" fill="#60a5fa"/>
        <path d="M8 21h8" stroke="#60a5fa" stroke-width="1.8" stroke-linecap="round"/>
      </svg>
      TVBox
    </button>
    <button class="app-btn" onclick="launchApp('netease')">
      <svg class="ic ic-app" viewBox="0 0 24 24" fill="none">
        <circle cx="12" cy="12" r="10" fill="#e11d48"/>
        <path d="M13.5 7.2v6.6a2.3 2.3 0 1 1-1.6-2.2V9.2l4.1-.9v4.7a2.1 2.1 0 1 1-1.5-2V7.2h-1z" fill="#fff"/>
      </svg>
      网易云
    </button>
    <button class="app-btn" onclick="launchApp('bili')">
      <svg class="ic ic-app" viewBox="0 0 24 24" fill="none">
        <path d="M8.5 4.5L10.5 7M15.5 4.5L13.5 7" stroke="#fb7185" stroke-width="1.8" stroke-linecap="round"/>
        <rect x="3" y="7" width="18" height="13" rx="3.5" fill="#fb7185" fill-opacity="0.18" stroke="#fb7185" stroke-width="1.8"/>
        <path d="M8.5 12v2.4M15.5 12v2.4" stroke="#fb7185" stroke-width="2.2" stroke-linecap="round"/>
      </svg>
      B站
    </button>
  </div>

  <div class="dpad-area">
    <div class="dpad">
      <button class="dir-btn dir-up" data-repeat="up" aria-label="上">
        <svg class="ic ic-lg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M18 15l-6-6-6 6"/></svg>
      </button>
      <button class="dir-btn dir-down" data-repeat="down" aria-label="下">
        <svg class="ic ic-lg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M6 9l6 6 6-6"/></svg>
      </button>
      <button class="dir-btn dir-left" data-repeat="left" aria-label="左">
        <svg class="ic ic-lg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M15 18l-6-6 6-6"/></svg>
      </button>
      <button class="dir-btn dir-right" data-repeat="right" aria-label="右">
        <svg class="ic ic-lg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18l6-6-6-6"/></svg>
      </button>
      <button class="ok-btn" onclick="sendKey('ok')">OK</button>
    </div>
  </div>

  <div class="row4">
    <button class="act-btn" onclick="sendKey('back')">
      <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 14L4 9l5-5"/><path d="M20 20v-7a4 4 0 0 0-4-4H4"/></svg>
      返回
    </button>
    <button class="act-btn" onclick="sendKey('home')">
      <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 10.5L12 3l9 7.5"/><path d="M5 9.5V20h14V9.5"/></svg>
      主页
    </button>
    <button class="act-btn" onclick="sendKey('menu')">
      <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M4 6h16M4 12h16M4 18h16"/></svg>
      菜单
    </button>
    <button class="act-btn" onclick="sendKey('play_pause')">
      <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="4,6 12,12 4,18" fill="currentColor"/><path d="M16 6v12M20 6v12"/></svg>
      播停
    </button>
  </div>

  <div class="row3">
    <button class="act-btn" data-repeat="vol_down">
      <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5"/><path d="M15.5 8.5a5 5 0 0 1 0 7"/></svg>
      音量 -
    </button>
    <button class="act-btn" onclick="sendKey('mute')">
      <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5"/><line x1="23" y1="9" x2="17" y2="15"/><line x1="17" y1="9" x2="23" y2="15"/></svg>
      静音
    </button>
    <button class="act-btn" data-repeat="vol_up">
      <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5"/><path d="M15.5 8.5a5 5 0 0 1 0 7"/><path d="M19 5a9 9 0 0 1 0 14"/></svg>
      音量 +
    </button>
  </div>

  <div class="row4">
    <button class="act-btn btn-red" onclick="sendKey('red')">
      <svg class="ic ic-sm" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21 11.5a8.38 8.38 0 0 1-.9 3.8 8.5 8.5 0 0 1-7.6 4.7 8.38 8.38 0 0 1-3.8-.9L3 21l1.9-5.7a8.38 8.38 0 0 1-.9-3.8 8.5 8.5 0 0 1 4.7-7.6 8.38 8.38 0 0 1 3.8-.9h.5a8.48 8.48 0 0 1 8 8v.5z"/></svg>
      评论
    </button>
    <button class="act-btn btn-green" onclick="sendKey('green')">
      <svg class="ic ic-sm" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="4" width="20" height="16" rx="3"/><path d="M6 9h7M15 9h3M6 14h4M12 14h6"/></svg>
      弹幕
    </button>
    <button class="act-btn" onclick="sendKey('input')">
      <svg class="ic ic-sm" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M2 12h10"/><path d="M9 9l3 3-3 3"/></svg>
      输入源
    </button>
    <button class="act-btn" onclick="launchApp('settings')">
      <svg class="ic ic-sm" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.01a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.01a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/></svg>
      设置
    </button>
  </div>

  <div class="text-box">
    <input id="txt" type="text" placeholder="输入英文/数字发送到电视..." enterkeyhint="send" />
    <button onclick="sendText()">发送</button>
  </div>
</div>
<div id="toast" class="toast"></div>

<script>
const dot = document.getElementById('dot');
const statusText = document.getElementById('statusText');
const toastEl = document.getElementById('toast');
const txtInput = document.getElementById('txt');
let toastTimer = null;
let idleTimer = null;
let currentIp = '';
let configuredIp = '';
let idleTimeoutMs = 120000;

function toast(msg) {
  toastEl.textContent = msg;
  toastEl.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toastEl.classList.remove('show'), 1500);
}

function markActive(ip) {
  if (ip) currentIp = ip;
  if (!currentIp) return;
  dot.className = 'dot on';
  statusText.textContent = '已连接 · ' + currentIp;
  clearTimeout(idleTimer);
  idleTimer = setTimeout(() => {
    dot.className = 'dot idle';
    statusText.textContent = '待机 · ' + currentIp + '（按键自动连）';
  }, idleTimeoutMs);
}

function applyStatus(d) {
  currentIp = d.ip || '';
  configuredIp = d.configuredIp || '';
  if (d.idleTimeoutSeconds) idleTimeoutMs = d.idleTimeoutSeconds * 1000;
  if (d.connected) {
    markActive();
  } else {
    clearTimeout(idleTimer);
    dot.className = 'dot off';
    statusText.textContent = d.error || '未连接电视';
  }
}

async function refreshStatus(force = false) {
  statusText.textContent = force ? '正在重连...' : '连接中...';
  try {
    const r = await fetch('/v1/remote/status' + (force ? '?refresh=1' : ''));
    applyStatus(await r.json());
  } catch (e) {
    clearTimeout(idleTimer);
    dot.className = 'dot off';
    statusText.textContent = '服务不可达';
  }
}

async function editIp() {
  const input = prompt('设置电视 IP（留空则自动扫描局域网）：', configuredIp || currentIp || '192.168.1.');
  if (input === null) return;
  statusText.textContent = '正在应用 IP...';
  try {
    const r = await fetch('/v1/remote/config?ip=' + encodeURIComponent(input.trim()));
    const d = await r.json();
    if (!r.ok) {
      toast(d.error || 'IP 格式无效');
      return;
    }
    applyStatus(d);
    toast(d.configuredIp ? '已保存 IP：' + d.configuredIp : '已恢复自动扫描');
  } catch (e) {
    toast('设置失败');
  }
}

async function sendKey(key, longPress = false) {
  if (navigator.vibrate) navigator.vibrate(12);
  try {
    const r = await fetch('/v1/remote/key?key=' + encodeURIComponent(key) + (longPress ? '&long=1' : ''));
    const d = await r.json().catch(() => ({}));
    if (r.ok && d.ok) {
      markActive(d.ip);
    } else {
      toast(d.error || '发送失败');
      refreshStatus(true);
    }
  } catch (e) {
    toast('网络异常');
  }
}

async function launchApp(app) {
  if (navigator.vibrate) navigator.vibrate(18);
  toast('正在打开...');
  try {
    const r = await fetch('/v1/remote/launch?app=' + encodeURIComponent(app));
    const d = await r.json().catch(() => ({}));
    if (r.ok && d.ok) {
      markActive(d.ip);
      toast('已启动 ' + d.name);
    } else {
      toast(d.error || '启动失败');
      refreshStatus(true);
    }
  } catch (e) {
    toast('网络异常');
  }
}

function confirmPower() {
  if (confirm('确定要按电视电源键（待机/唤醒）吗？')) {
    sendKey('power');
  }
}

async function sendText() {
  const val = txtInput.value.trim();
  if (!val) return;
  try {
    const r = await fetch('/v1/remote/text?text=' + encodeURIComponent(val));
    const d = await r.json().catch(() => ({}));
    if (r.ok && d.ok) {
      txtInput.value = '';
      markActive(d.ip);
      toast('已发送');
    } else {
      toast(d.error || '发送失败');
      refreshStatus(true);
    }
  } catch (e) {
    toast('网络异常');
  }
}

txtInput.addEventListener('keydown', (e) => {
  if (e.key === 'Enter') sendText();
});

// 方向键和音量键支持长按连发
document.querySelectorAll('[data-repeat]').forEach((btn) => {
  const key = btn.getAttribute('data-repeat');
  let holdTimer = null;
  let repeatTimer = null;
  const start = (e) => {
    e.preventDefault();
    sendKey(key);
    holdTimer = setTimeout(() => {
      repeatTimer = setInterval(() => sendKey(key), 180);
    }, 420);
  };
  const stop = () => {
    clearTimeout(holdTimer);
    clearInterval(repeatTimer);
  };
  btn.addEventListener('touchstart', start, { passive: false });
  btn.addEventListener('touchend', stop);
  btn.addEventListener('touchcancel', stop);
  btn.addEventListener('mousedown', start);
  btn.addEventListener('mouseup', stop);
  btn.addEventListener('mouseleave', stop);
});

refreshStatus(false);
</script>
</body>
</html>
"""
