"""抖音扫码登录：通过无头 Chromium（Playwright）过掉 sso.douyin.com 的 JS 校验，
拦截官方登录二维码链接返给电视显示；手机抖音 App 扫码确认后，自动把 Cookie 保存到
服务端本机文件（权限 600），并立即关闭浏览器释放内存。
"""
from __future__ import annotations

import os
import threading
import time
import urllib.parse
import uuid
from pathlib import Path
from typing import Callable

from platform_common import PlatformResolverError

USER_AGENT = (
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
)
SESSION_TTL_SECONDS = 180.0
QR_CACHE_REUSE_SECONDS = 90.0
QR_WAIT_TIMEOUT_SECONDS = 25.0


def sid_guard_expires_at(cookie: str) -> tuple[str, bool]:
    """从 sid_guard=<sid>|<start_ts>|<max_age>|<date> 解析到期日期与是否过期。"""
    for part in cookie.split(";"):
        name, _, value = part.strip().partition("=")
        if name != "sid_guard" or not value:
            continue
        fields = urllib.parse.unquote(value).split("|")
        if len(fields) >= 3 and fields[1].isdigit() and fields[2].isdigit():
            exp_ts = int(fields[1]) + int(fields[2])
            return time.strftime("%Y-%m-%d", time.localtime(exp_ts)), exp_ts <= int(time.time())
    return "", False


class _DouyinQrSession:
    """单次扫码登录会话：在独立线程里跑 Playwright，扫码完成或超时后自动清理。"""

    def __init__(self, key: str, on_cookie: Callable[[str], None]) -> None:
        self.key = key
        self.on_cookie = on_cookie
        self.created_at = time.monotonic()
        self.ready_event = threading.Event()
        self.stop_event = threading.Event()
        self.qr_url: str = ""
        self.state: str = "waiting"  # waiting | scanned | expired | success | error
        self.message: str = "请用抖音 App 扫码"
        self.error: str = ""
        self._thread = threading.Thread(target=self._run, name=f"douyin-qr-{key[:6]}", daemon=True)
        self._thread.start()

    def is_reusable(self) -> bool:
        return (
            bool(self.qr_url)
            and self.state == "waiting"
            and not self.stop_event.is_set()
            and self._thread.is_alive()
            and (time.monotonic() - self.created_at) < QR_CACHE_REUSE_SECONDS
        )

    def stop(self) -> None:
        self.stop_event.set()

    def _run(self) -> None:
        try:
            from playwright.sync_api import sync_playwright
        except Exception as exc:
            self.state = "error"
            self.error = f"服务端未安装 Playwright：{exc}"
            self.ready_event.set()
            return

        deadline = time.monotonic() + SESSION_TTL_SECONDS
        try:
            with sync_playwright() as pw:
                browser = pw.chromium.launch(
                    headless=True,
                    channel="chromium",
                    args=[
                        "--disable-blink-features=AutomationControlled",
                        "--no-sandbox",
                    ],
                )
                context = browser.new_context(
                    user_agent=USER_AGENT,
                    viewport={"width": 1280, "height": 800},
                    locale="zh-CN",
                )
                page = context.new_page()

                def on_response(resp) -> None:
                    url = resp.url
                    if "/get_qrcode" in url:
                        try:
                            payload = resp.json()
                            data = payload.get("data") if isinstance(payload, dict) else {}
                            qr_url = str((data or {}).get("qrcode_index_url") or "").strip()
                            if qr_url and not self.qr_url:
                                self.qr_url = qr_url
                                self.ready_event.set()
                        except Exception:
                            pass
                    elif "/check_qrconnect" in url:
                        try:
                            payload = resp.json()
                            data = payload.get("data") if isinstance(payload, dict) else {}
                            st = str((data or {}).get("status") or "")
                            if st == "1":
                                self.state = "waiting"
                                self.message = "请用抖音 App 扫码"
                            elif st == "2":
                                self.state = "scanned"
                                self.message = "已扫码，请在手机上确认登录"
                            elif st == "5":
                                self.state = "expired"
                                self.message = "二维码已过期，请重新获取"
                                self.stop_event.set()
                            elif st == "3":
                                self.message = "正在保存登录状态..."
                        except Exception:
                            pass

                page.on("response", on_response)
                page.goto("https://live.douyin.com/", wait_until="domcontentloaded", timeout=20000)

                # 等页面 React 挂载完成，每 1.5 秒尝试点击一次「登录」按钮直到拦截到二维码
                qr_deadline = time.monotonic() + QR_WAIT_TIMEOUT_SECONDS
                next_click_at = time.monotonic() + 1.5
                while not self.ready_event.is_set() and not self.stop_event.is_set() and time.monotonic() < qr_deadline:
                    if time.monotonic() >= next_click_at:
                        for selector in (
                            "button:has-text('登录')",
                            "[data-e2e='login-button']",
                        ):
                            try:
                                loc = page.locator(selector).first
                                if loc.is_visible(timeout=400):
                                    loc.click(timeout=1500)
                                    break
                            except Exception:
                                continue
                        next_click_at = time.monotonic() + 1.5
                    page.wait_for_timeout(300)

                if not self.qr_url:
                    self.state = "error"
                    self.error = "未能获取抖音登录二维码，请稍后重试"
                    self.ready_event.set()
                    browser.close()
                    return

                # 轮询 Cookie，一旦出现 sessionid / sid_tt 即登录成功
                while not self.stop_event.is_set() and time.monotonic() < deadline:
                    cookies = context.cookies(["https://live.douyin.com", "https://www.douyin.com"])
                    cookie_map = {c["name"]: c["value"] for c in cookies if c.get("name") and c.get("value")}
                    if "sessionid" in cookie_map or "sid_tt" in cookie_map:
                        cookie_str = "; ".join(f"{k}={v}" for k, v in cookie_map.items())
                        self.on_cookie(cookie_str)
                        self.state = "success"
                        self.message = "抖音登录成功（已解锁原画 / 蓝光）"
                        break
                    page.wait_for_timeout(800)

                if self.state in ("waiting", "scanned") and time.monotonic() >= deadline:
                    self.state = "expired"
                    self.message = "二维码已过期，请重新获取"
                browser.close()
        except Exception as exc:
            self.state = "error"
            self.error = f"抖音扫码服务异常：{exc}"
            self.ready_event.set()


class DouyinLogin:
    def __init__(
        self,
        cookie_path: Path,
        on_cookie_changed: Callable[[str], None],
    ) -> None:
        self.cookie_path = cookie_path
        self.on_cookie_changed = on_cookie_changed
        self._lock = threading.Lock()
        self._session: _DouyinQrSession | None = None

    def saved_cookie(self) -> str:
        try:
            return self.cookie_path.read_text(encoding="utf-8").strip()
        except OSError:
            return ""

    def _save(self, cookie: str) -> None:
        self.cookie_path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.cookie_path.with_suffix(".tmp")
        fd = os.open(str(tmp), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                handle.write(cookie)
        except Exception:
            try:
                tmp.unlink(missing_ok=True)
            except OSError:
                pass
            raise
        os.replace(str(tmp), str(self.cookie_path))
        self.on_cookie_changed(cookie)

    def status(self) -> dict[str, object]:
        cookie = self.saved_cookie() or os.environ.get("TVBOX_PLATFORM_LIVE_DOUYIN_COOKIE", "").strip()
        if not cookie:
            return {"loggedIn": False, "hasCookie": False, "expired": False, "expireDate": "", "message": ""}
        self.on_cookie_changed(cookie)
        has_session = any(k in cookie for k in ("sessionid=", "sid_tt=", "sid_guard="))
        expire_date, expired = sid_guard_expires_at(cookie)
        return {
            "loggedIn": has_session and not expired,
            "hasCookie": True,
            "expired": expired,
            "expireDate": expire_date,
            "message": "",
        }

    def generate(self, force: bool = False) -> dict[str, str]:
        with self._lock:
            if not force and self._session is not None and self._session.is_reusable():
                return {"url": self._session.qr_url, "qrcodeKey": self._session.key}
            if self._session is not None:
                self._session.stop()
            key = uuid.uuid4().hex
            session = _DouyinQrSession(key=key, on_cookie=self._save)
            self._session = session
        session.ready_event.wait(timeout=QR_WAIT_TIMEOUT_SECONDS + 5.0)
        if not session.qr_url:
            raise PlatformResolverError(session.error or "获取抖音登录二维码超时")
        return {"url": session.qr_url, "qrcodeKey": key}

    def poll(self, qrcode_key: str) -> dict[str, object]:
        with self._lock:
            session = self._session
        if session is None or session.key != qrcode_key:
            return {"state": "expired", "message": "二维码已失效，请重新获取"}
        if session.state == "error":
            return {"state": "error", "message": session.error or "抖音扫码失败"}
        return {"state": session.state, "message": session.message}

    def logout(self) -> None:
        with self._lock:
            if self._session is not None:
                self._session.stop()
                self._session = None
        try:
            if self.cookie_path.is_file():
                self.cookie_path.unlink()
        except OSError:
            pass
        self.on_cookie_changed("")
