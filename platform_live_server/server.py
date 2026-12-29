"""TVBox 斗鱼平台直播测试服务。

服务只解析和短暂缓存播放地址；电视端仍直接请求斗鱼 CDN，不经由本服务转发视频。
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import socket
import threading
import time
import traceback
from dataclasses import asdict, dataclass
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

import requests

# 国内部分宽带 IPv6 TCP 443 不可达，requests/urllib3 默认逐个尝试 IPv6 会卡几十秒才回退 IPv4；
# 默认强制走 IPv4（如需恢复 IPv6 可设环境变量 TVBOX_ALLOW_IPV6=1）。
if os.environ.get("TVBOX_ALLOW_IPV6") != "1":
    try:
        import urllib3.util.connection as _urllib3_cn

        _urllib3_cn.allowed_gai_family = lambda: socket.AF_INET
    except Exception:
        pass

import shutil

import tvbox_live_sync
from douyin_login import DouyinLogin
from douyin_resolver import DouyinResolver
from douyin_short_video import DouyinShortVideo
from network import configure_ipv4_preference
from platform_common import (
    PlatformResolverError,
    ResolvedLiveStream,
    rank_live_candidates_by_speed,
)
from short_video_base import ShortVideoProvider
from tv_remote import REMOTE_HTML, TvRemoteController
from xhs_live_resolver import XhsLiveResolver
from xhs_short_video import XhsShortVideo


SERVER_CONFIG_PATH = Path(__file__).with_name("config.json")
XHS_COOKIE_PATH = Path(__file__).with_name("xhs_cookie.txt")  # 小红书扫码登录后的 Cookie（600，.gitignore）
# 电视直播源同步的开关和参数（不存在就不开启）；示例见 live_sync.example.json
LIVE_SYNC_CONFIG_PATH = Path(__file__).with_name("live_sync.json")
DOUYIN_COOKIE_PATH = Path(__file__).with_name("douyin_cookie.txt")
LIVE_SYNC_FILES = ("live.txt", "live.status.json")
CATEGORY_CACHE_SECONDS = 600


class LiveSyncRunner:
    """后台线程：定时运行 tvbox_live_sync（远程没变化就跳过），结果放在 data_dir，
    由本服务的 /tvbox/live.txt、/tvbox/live.status.json 提供给电视和 Homepage。
    mirror_dirs：额外复制一份过去（给还在读旧地址的 APK 过渡用）。"""

    def __init__(self, data_dir: Path, interval_seconds: int, first_delay_seconds: int, mirror_dirs: list[Path]):
        self.data_dir = data_dir
        self.interval_seconds = interval_seconds
        self.first_delay_seconds = first_delay_seconds
        self.mirror_dirs = mirror_dirs
        self.output = data_dir / "live.txt"
        self._run_lock = threading.Lock()

    @classmethod
    def from_config(cls, path: Path) -> "LiveSyncRunner | None":
        try:
            config = json.loads(path.read_text(encoding="utf-8"))
        except FileNotFoundError:
            return None
        if not config.get("enabled", True):
            return None
        base = path.parent
        return cls(
            data_dir=(base / config.get("dataDir", "data")).expanduser(),
            interval_seconds=max(60, int(config.get("intervalMinutes", 15)) * 60),
            first_delay_seconds=max(0, int(config.get("firstDelaySeconds", 30))),
            mirror_dirs=[Path(item).expanduser() for item in config.get("mirrorDirs", [])],
        )

    def start(self) -> None:
        self.data_dir.mkdir(parents=True, exist_ok=True)
        tvbox_live_sync.LOG_PATH = str(self.data_dir / "sync.log")
        threading.Thread(target=self._loop, name="live-sync", daemon=True).start()

    def file_path(self, name: str) -> Path | None:
        return self.data_dir / name if name in LIVE_SYNC_FILES else None

    def _loop(self) -> None:
        time.sleep(self.first_delay_seconds)
        while True:
            started = time.monotonic()
            self.run_once()
            time.sleep(max(1.0, self.interval_seconds - (time.monotonic() - started)))

    def run_once(self, force: bool = False) -> None:
        if not self._run_lock.acquire(blocking=False):
            return  # 上一轮还没扫完
        try:
            tvbox_live_sync.main(["--output", str(self.output), *(["--force"] if force else [])])
        except BaseException as error:  # noqa: BLE001 - SystemExit / 网络错误都不能让线程退出
            stamp = time.strftime("%Y-%m-%d %H:%M:%S")
            tvbox_live_sync.log(f"{stamp} 同步失败：{error!r}")
            # 写进状态，Homepage 卡片能看到失败（上次的统计和直播源保留不动）
            status_path = str(self.data_dir / "live.status.json")
            try:
                tvbox_live_sync.save_status(
                    status_path, tvbox_live_sync.read_status(status_path),
                    checkedAt=stamp, lastResult=f"失败：{str(error)[:60]}",
                )
            except OSError:
                pass
        finally:
            self._run_lock.release()
        self._mirror()

    def _mirror(self) -> None:
        for directory in self.mirror_dirs:
            try:
                directory.mkdir(parents=True, exist_ok=True)
                for name in LIVE_SYNC_FILES:
                    source = self.data_dir / name
                    if source.exists():
                        temp = directory / f".{name}.tmp"
                        shutil.copyfile(source, temp)
                        temp.replace(directory / name)
            except OSError as error:
                tvbox_live_sync.log(f"复制到 {directory} 失败：{error}")
SERVICE_NAME = "tvbox-platform-live"
SERVICE_VERSION = 7


@dataclass(frozen=True)
class PlatformSite:
    id: str
    name: str
    description: str


class StreamCache:
    def __init__(self, cache_seconds: int):
        self.cache_seconds = cache_seconds
        self._values: dict[tuple[str, str], tuple[float, ResolvedLiveStream]] = {}
        self._lock = threading.Lock()

    def get_or_resolve(
        self,
        site: str,
        room_id: str,
        resolve,
    ) -> tuple[ResolvedLiveStream, int]:
        now = time.time()
        key = (site.lower(), room_id)
        with self._lock:
            cached = self._values.get(key)
            if cached is not None and now - cached[0] < self.cache_seconds:
                remaining = max(0, int(self.cache_seconds - (now - cached[0])))
                return cached[1], remaining

        resolved = resolve(room_id)
        with self._lock:
            self._values[key] = (now, resolved)
        return resolved, self.cache_seconds

    def clear_site(self, site: str) -> None:
        with self._lock:
            for key in [key for key in self._values if key[0] == site.lower()]:
                del self._values[key]

    def resolve_fresh(self, site: str, room_id: str, resolve) -> tuple[ResolvedLiveStream, int]:
        resolved = resolve(room_id)
        with self._lock:
            self._values[(site.lower(), room_id)] = (time.time(), resolved)
        return resolved, self.cache_seconds


def load_server_config(config_path: Path) -> dict[str, object]:
    """读取本机服务端配置（config.json），不存在或格式异常时返回默认空配置。"""
    if not config_path.is_file():
        return {}
    try:
        raw = json.loads(config_path.read_text(encoding="utf-8"))
        return raw if isinstance(raw, dict) else {}
    except Exception:
        return {}


def is_remote_enabled(config: dict[str, object]) -> bool:
    """电视遥控器服务默认关闭，需在 config.json 将 remote.enabled 设为 true 或设 TVBOX_REMOTE_ENABLED=1。"""
    env_val = os.environ.get("TVBOX_REMOTE_ENABLED", "").strip().lower()
    if env_val in {"1", "true", "yes", "on"}:
        return True
    if env_val in {"0", "false", "no", "off"}:
        return False
    remote_cfg = config.get("remote")
    if isinstance(remote_cfg, dict):
        return bool(remote_cfg.get("enabled", False))
    return False


class LiveService:
    def __init__(
        self,
        cache_seconds: int,
        request_timeout_seconds: int,
        remote_enabled: bool = False,
        config_path: Path = SERVER_CONFIG_PATH,
    ):
        self.cache = StreamCache(cache_seconds=cache_seconds)
        self._category_cache: dict[str, tuple[float, dict[str, object]]] = {}
        self._category_cache_lock = threading.Lock()
        self.adapters = {
            "douyin": DouyinResolver(
                timeout_seconds=request_timeout_seconds,
                cookie=os.environ.get("TVBOX_PLATFORM_LIVE_DOUYIN_COOKIE", ""),
            ),
            "xhs": XhsLiveResolver(cookie_path=XHS_COOKIE_PATH),
        }

        self.live_sync = LiveSyncRunner.from_config(LIVE_SYNC_CONFIG_PATH)
        self.tv_remote = TvRemoteController(config_path=config_path) if remote_enabled else None
        self.xhs = XhsShortVideo(XHS_COOKIE_PATH)
        self.douyin_video = DouyinShortVideo(
            timeout_seconds=request_timeout_seconds,
            cookie=os.environ.get("TVBOX_PLATFORM_LIVE_DOUYIN_COOKIE", ""),
        )
        self.short_video_providers: dict[str, ShortVideoProvider] = {
            "xhs": self.xhs,
            "douyin": self.douyin_video,
        }
        self.douyin_login = DouyinLogin(
            cookie_path=DOUYIN_COOKIE_PATH,
            on_cookie_changed=self._set_douyin_cookie,
        )
        saved_douyin = self.douyin_login.saved_cookie()
        if saved_douyin:
            self._set_douyin_cookie(saved_douyin)

    def _set_douyin_cookie(self, cookie: str) -> None:
        self.adapters["douyin"].cookie = cookie
        self.douyin_video.cookie = cookie

    def sites(self) -> list[PlatformSite]:
        return [
            PlatformSite(adapter.site_id, adapter.site_name, adapter.description)
            for adapter in self.adapters.values()
        ]

    def _adapter(self, site: str):
        normalized = site.strip().lower()
        adapter = self.adapters.get(normalized)
        if adapter is None:
            raise PlatformResolverError(f"暂不支持直播平台：{site}")
        return adapter

    def categories(self, site: str) -> dict[str, object]:
        adapter = self._adapter(site)
        with self._category_cache_lock:
            cached = self._category_cache.get(adapter.site_id)
            if cached is not None and cached[0] > time.monotonic():
                return cached[1]
        parent_categories, categories = adapter.get_category_tree()
        payload: dict[str, object] = {
            "site": adapter.site_id,
            "parentCategories": [
                {
                    "id": category.id,
                    "name": category.name,
                    "cover": category.cover,
                }
                for category in parent_categories
            ],
            "categories": [
                {
                    "id": category.id,
                    "name": category.name,
                    "parentId": category.parent_id,
                    "parentName": category.parent_name,
                    "cover": category.cover,
                }
                for category in categories
            ],
        }
        if categories:
            with self._category_cache_lock:
                self._category_cache[adapter.site_id] = (time.monotonic() + CATEGORY_CACHE_SECONDS, payload)
        return payload

    def rooms(self, site: str, category_id: str, page: int) -> dict[str, object]:
        adapter = self._adapter(site)
        result = adapter.get_category_rooms(category_id, page)
        normalized_page = max(1, page)
        return {
            "site": adapter.site_id,
            "categoryId": category_id,
            "page": normalized_page,
            "pageCount": result.page_count,
            "hasMore": normalized_page < result.page_count,
            "rooms": [
                {
                    "roomId": room.room_id,
                    "title": room.title,
                    "anchor": room.anchor,
                    "cover": room.cover,
                    "online": room.online,
                    "categoryId": room.category_id,
                    "categoryName": room.category_name,
                }
                for room in result.rooms
            ],
        }

    def danmaku_info(self, site: str, room_id: str) -> dict[str, object]:
        adapter = self._adapter(site)
        getter = getattr(adapter, "get_danmaku_info", None)
        if getter is None:
            raise PlatformResolverError(f"暂不支持 {adapter.site_name} 弹幕引导接口")
        return getter(room_id)

    def room_statuses(self, items: list[tuple[str, str]]) -> dict[str, object]:
        unique_items: list[tuple[str, str]] = []
        seen: set[tuple[str, str]] = set()
        for site, room_id in items[:30]:
            key = (site.strip().lower(), room_id.strip())
            if key[0] and key[1] and key not in seen:
                seen.add(key)
                unique_items.append(key)

        def check_one(site: str, room_id: str) -> tuple[str, dict[str, object]]:
            item_key = f"{site}:{room_id}"
            try:
                adapter = self._adapter(site)
                getter = getattr(adapter, "get_room_status", None)
                if getter is None:
                    return item_key, {"live": None}
                status = getter(room_id)
                return item_key, status if isinstance(status, dict) else {"live": None}
            except Exception:
                return item_key, {"live": None}

        statuses: dict[str, dict[str, object]] = {}
        if unique_items:
            with concurrent.futures.ThreadPoolExecutor(max_workers=min(6, len(unique_items))) as pool:
                futures = [pool.submit(check_one, site, rid) for site, rid in unique_items]
                for future in concurrent.futures.as_completed(futures):
                    key, val = future.result()
                    statuses[key] = val
        return {"statuses": statuses}

    def resolve(self, site: str, room_input: str, force_refresh: bool = False) -> dict[str, object]:
        adapter = self._adapter(site)
        normalizer = getattr(adapter, "normalize_room_id", None) or getattr(adapter, "_parse_room_id", None)
        if normalizer is None:
            raise PlatformResolverError(f"{adapter.site_name}未提供房间号归一化方法")
        room_id = normalizer(room_input)
        stream, cache_remaining = (
            self.cache.resolve_fresh(adapter.site_id, room_id, adapter.resolve)
            if force_refresh
            else self.cache.get_or_resolve(adapter.site_id, room_id, adapter.resolve)
        )
        ranked_candidates = rank_live_candidates_by_speed(stream.candidates)
        primary = ranked_candidates[0] if ranked_candidates else None
        return {
            "live": True,
            "roomId": stream.room_id,
            "title": stream.title,
            "anchor": stream.anchor,
            "quality": stream.quality,
            "protocol": primary.protocol if primary else stream.protocol,
            "isLoop": stream.is_loop,
            "url": primary.url if primary else stream.url,
            "headers": stream.headers,
            "streams": [
                {
                    "cdn": candidate.cdn,
                    "url": candidate.url,
                    "protocol": candidate.protocol,
                }
                for candidate in ranked_candidates
            ],
            "cacheSecondsRemaining": cache_remaining,
        }


def create_handler(service: LiveService):
    class LiveRequestHandler(BaseHTTPRequestHandler):
        def do_POST(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            request = urlparse(self.path)
            if request.path == "/v1/remote/stream/stop":
                if service.tv_remote is None:
                    self._write_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "遥控器服务未开启"})
                    return
                self._write_json(HTTPStatus.OK, service.tv_remote.stop_stream())
                return
            self._write_json(HTTPStatus.METHOD_NOT_ALLOWED, {"error": "Method not allowed"})

        def do_GET(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            request = urlparse(self.path)
            query = parse_qs(request.query)
            try:
                if request.path == "/health":
                    self._write_json(
                        HTTPStatus.OK,
                        {"status": "ok", "service": SERVICE_NAME, "version": SERVICE_VERSION},
                    )
                    return
                if (
                    request.path in ("/remote", "/remote/")
                    or request.path.startswith("/remote/icons/")
                    or request.path.startswith("/v1/remote/")
                ) and service.tv_remote is None:
                    self._write_json(
                        HTTPStatus.NOT_FOUND,
                        {"ok": False, "error": "遥控器服务未开启（可在 config.json 中将 remote.enabled 设为 true）"},
                    )
                    return
                if request.path in ("/remote", "/remote/"):
                    payload = REMOTE_HTML.encode("utf-8")
                    self.send_response(int(HTTPStatus.OK))
                    self.send_header("Content-Type", "text/html; charset=utf-8")
                    self.send_header("Cache-Control", "no-store")
                    self.send_header("Content-Length", str(len(payload)))
                    self.end_headers()
                    self.wfile.write(payload)
                    return
                if request.path.startswith("/remote/icons/"):
                    icon_name = request.path.removeprefix("/remote/icons/")
                    allowed = {
                        "tvbox.svg": "image/svg+xml",
                        "netease.png": "image/png",
                        "bili.png": "image/png",
                    }
                    mime = allowed.get(icon_name)
                    icon_path = Path(__file__).resolve().parent / "remote_icons" / icon_name
                    if mime and icon_path.is_file():
                        data = icon_path.read_bytes()
                        self.send_response(int(HTTPStatus.OK))
                        self.send_header("Content-Type", mime)
                        self.send_header("Cache-Control", "public, max-age=86400")
                        self.send_header("Content-Length", str(len(data)))
                        self.end_headers()
                        self.wfile.write(data)
                    else:
                        self._write_json(HTTPStatus.NOT_FOUND, {"error": "图标不存在"})
                    return
                if request.path == "/v1/remote/status":
                    refresh = query.get("refresh", [""])[0].lower() in {"1", "true"}
                    self._write_json(HTTPStatus.OK, service.tv_remote.status(force_reconnect=refresh))
                    return
                if request.path == "/v1/remote/config":
                    ip_val = self._single_query(query, "ip")
                    try:
                        self._write_json(HTTPStatus.OK, service.tv_remote.set_configured_ip(ip_val))
                    except (ValueError, RuntimeError) as error:
                        self._write_json(HTTPStatus.BAD_REQUEST, {"ok": False, "error": str(error)})
                    return
                if request.path == "/v1/remote/key":
                    key_name = self._single_query(query, "key")
                    long_press = query.get("long", [""])[0].lower() in {"1", "true"}
                    try:
                        self._write_json(HTTPStatus.OK, service.tv_remote.send_key(key_name, long_press=long_press))
                    except (ValueError, RuntimeError) as error:
                        self._write_json(HTTPStatus.BAD_REQUEST, {"ok": False, "error": str(error)})
                    return
                if request.path == "/v1/remote/launch":
                    app_id = self._single_query(query, "app")
                    try:
                        self._write_json(HTTPStatus.OK, service.tv_remote.launch_app(app_id))
                    except (ValueError, RuntimeError) as error:
                        self._write_json(HTTPStatus.BAD_REQUEST, {"ok": False, "error": str(error)})
                    return
                if request.path == "/v1/remote/text":
                    text_val = self._single_query(query, "text")
                    try:
                        self._write_json(HTTPStatus.OK, service.tv_remote.send_text(text_val))
                    except (ValueError, RuntimeError) as error:
                        self._write_json(HTTPStatus.BAD_REQUEST, {"ok": False, "error": str(error)})
                    return
                if request.path == "/v1/remote/stream/stop":
                    self._write_json(HTTPStatus.OK, service.tv_remote.stop_stream())
                    return
                if request.path == "/v1/remote/stream":
                    self.send_response(int(HTTPStatus.OK))
                    self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=frame")
                    self.send_header("Cache-Control", "no-store, no-cache, must-revalidate")
                    self.send_header("Pragma", "no-cache")
                    self.end_headers()
                    stop_event = threading.Event()
                    try:
                        for chunk in service.tv_remote.iter_mjpeg_stream(stop_event):
                            self.wfile.write(chunk)
                            self.wfile.flush()
                    except (BrokenPipeError, ConnectionResetError, OSError):
                        pass
                    finally:
                        stop_event.set()
                    return
                if request.path == "/v1/live/sites":
                    self._write_json(
                        HTTPStatus.OK,
                        {"sites": [asdict(site) for site in service.sites()]},
                    )
                    return
                if request.path == "/v1/live/categories":
                    self._write_json(
                        HTTPStatus.OK,
                        service.categories(site=self._single_query(query, "site")),
                    )
                    return
                if request.path == "/v1/live/rooms":
                    self._write_json(
                        HTTPStatus.OK,
                        service.rooms(
                            site=self._single_query(query, "site"),
                            category_id=self._single_query(query, "categoryId"),
                            page=self._page_query(query),
                        ),
                    )
                    return
                if request.path.startswith("/tvbox/"):
                    self._write_live_sync_file(request.path.removeprefix("/tvbox/"))
                    return
                if request.path == "/v1/douyin/login/status":
                    self._write_json(HTTPStatus.OK, service.douyin_login.status())
                    return
                if request.path == "/v1/douyin/login/qrcode":
                    self._write_json(HTTPStatus.OK, service.douyin_login.generate())
                    return
                if request.path == "/v1/douyin/login/poll":
                    self._write_json(
                        HTTPStatus.OK,
                        service.douyin_login.poll(self._single_query(query, "key")),
                    )
                    return
                if request.path == "/v1/douyin/login/logout":
                    service.douyin_login.logout()
                    self._write_json(HTTPStatus.OK, {"loggedIn": False})
                    return
                if request.path.startswith("/v1/"):
                    parts = request.path.removeprefix("/v1/").split("/", 1)
                    if len(parts) == 2 and parts[0] in service.short_video_providers:
                        provider = service.short_video_providers[parts[0]]
                        self._write_json(HTTPStatus.OK, provider.dispatch(parts[1], query, self._single_query))
                        return
                if request.path == "/v1/live/rooms/status":
                    raw_items = self._single_query(query, "items")
                    pairs: list[tuple[str, str]] = []
                    for token in raw_items.split(","):
                        if ":" in token:
                            site_part, room_part = token.split(":", 1)
                            if site_part.strip() and room_part.strip():
                                pairs.append((site_part.strip(), room_part.strip()))
                    self._write_json(HTTPStatus.OK, service.room_statuses(pairs))
                    return

                if request.path == "/v1/live/danmaku/stream":
                    site = self._single_query(query, "site")
                    room_id = self._single_query(query, "roomId") or self._single_query(query, "room")
                    self._write_danmaku_sse(site, room_id)
                    return

                if request.path == "/v1/live/danmaku/info":
                    site = self._single_query(query, "site")
                    room_id = self._single_query(query, "roomId") or self._single_query(query, "room")
                    if not site or not room_id:
                        self._write_json(HTTPStatus.BAD_REQUEST, {"error": "请提供 site 和 roomId 参数"})
                        return
                    self._write_json(HTTPStatus.OK, service.danmaku_info(site, room_id))
                    return

                if request.path == "/v1/live/resolve":
                    site = self._single_query(query, "site")
                    room_id = self._single_query(query, "roomId")
                    force_refresh = query.get("refresh", [""])[0].lower() in {"1", "true"}
                    self._write_json(
                        HTTPStatus.OK,
                        service.resolve(
                            site=site,
                            room_input=room_id,
                            force_refresh=force_refresh,
                        ),
                    )
                    return
                self._write_json(HTTPStatus.NOT_FOUND, {"error": "接口不存在"})
            except PlatformResolverError as error:
                self._write_json(HTTPStatus.BAD_REQUEST, {"error": str(error)})
            except requests.RequestException as error:
                self._write_json(HTTPStatus.BAD_GATEWAY, {"error": f"请求平台失败：{error}"})
            except Exception:  # noqa: BLE001 - 服务端详细错误仅写入本机日志
                traceback.print_exc()
                self._write_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "解析服务内部错误，请查看电脑终端日志"})

        def _write_danmaku_sse(self, site: str, room_id: str) -> None:
            adapter = service._adapter(site)  # noqa: SLF001
            stream_fn = getattr(adapter, "stream_danmaku", None)
            if not callable(stream_fn):
                self._write_json(HTTPStatus.BAD_REQUEST, {"error": f"{site} 暂不支持弹幕流桥接"})
                return
            self.send_response(HTTPStatus.OK.value)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()
            try:
                self.wfile.write(b": connected\n\n")
                self.wfile.flush()
            except OSError:
                return

            def _emit(sender: str, text: str) -> bool:
                payload = json.dumps({"sender": sender, "text": text}, ensure_ascii=False, separators=(",", ":"))
                try:
                    self.wfile.write(f"data: {payload}\n\n".encode("utf-8"))
                    self.wfile.flush()
                    return True
                except OSError:
                    return False

            try:
                stream_fn(room_id, _emit)
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            except Exception as error:  # noqa: BLE001
                err_payload = json.dumps({"error": str(error)}, ensure_ascii=False, separators=(",", ":"))
                try:
                    self.wfile.write(f"event: error\ndata: {err_payload}\n\n".encode("utf-8"))
                    self.wfile.flush()
                except OSError:
                    pass

        def _write_live_sync_file(self, name: str) -> None:
            path = service.live_sync.file_path(name) if service.live_sync else None
            if path is None or not path.exists():
                self._write_json(HTTPStatus.NOT_FOUND, {"error": "直播源还没有生成"})
                return
            data = path.read_bytes()
            content_type = "application/json" if name.endswith(".json") else "text/plain"
            self.send_response(HTTPStatus.OK.value)
            self.send_header("Content-Type", f"{content_type}; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

        def _single_query(self, query: dict[str, list[str]], name: str) -> str:
            value = query.get(name, [""])[0].strip()
            if not value:
                raise PlatformResolverError(f"缺少参数：{name}")
            return value

        def _page_query(self, query: dict[str, list[str]]) -> int:
            value = query.get("page", ["1"])[0].strip()
            try:
                return max(1, int(value))
            except ValueError as error:
                raise PlatformResolverError("页码必须为正整数") from error

        def _write_json(self, status: HTTPStatus, body: dict[str, object]) -> None:
            data = json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            self.send_response(status.value)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, format: str, *args: object) -> None:
            print(f"[{self.log_date_time_string()}] {format % args}", flush=True)

    return LiveRequestHandler


def main() -> None:
    parser = argparse.ArgumentParser(description="TVBox 多平台直播解析服务")
    parser.add_argument("--host", default="0.0.0.0", help="监听地址，默认允许局域网访问")
    parser.add_argument("--port", default=8868, type=int, help="监听端口，默认 8868")
    parser.add_argument("--config", default=str(SERVER_CONFIG_PATH), help="服务端功能开关配置文件路径（默认 config.json）")
    parser.add_argument("--cache-seconds", default=30, type=int, help="成功直链的短缓存时间")
    parser.add_argument("--timeout", default=10, type=int, help="请求平台及验证 CDN 的超时秒数")
    args = parser.parse_args()

    if os.environ.get("TVBOX_ALLOW_IPV6") != "1":
        configure_ipv4_preference()
    config_path = Path(args.config)
    server_config = load_server_config(config_path)
    remote_enabled = is_remote_enabled(server_config)

    service = LiveService(
        cache_seconds=max(0, args.cache_seconds),
        request_timeout_seconds=max(1, args.timeout),
        remote_enabled=remote_enabled,
        config_path=config_path,
    )
    server = ThreadingHTTPServer((args.host, args.port), create_handler(service))
    if service.live_sync is not None:
        service.live_sync.start()
        print(f"电视直播源同步：每 {service.live_sync.interval_seconds // 60} 分钟检查，GET /tvbox/live.txt", flush=True)
    if service.tv_remote is not None:
        print("电视遥控器：已开启（GET /remote）", flush=True)
    else:
        print("电视遥控器：未开启（默认关闭，可在 config.json 中将 remote.enabled 设为 true 开启）", flush=True)
    print(f"{SERVICE_NAME} 已启动：http://{args.host}:{args.port}", flush=True)
    print("健康检查：GET /health", flush=True)
    print("平台列表：GET /v1/live/sites", flush=True)
    print("分类目录：GET /v1/live/categories?site=douyin|xhs", flush=True)
    print("分类房间：GET /v1/live/rooms?site=douyin&categoryId=...&page=1", flush=True)
    print("播放解析：GET /v1/live/resolve?site=douyin&roomId=...", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n服务已停止。", flush=True)
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
