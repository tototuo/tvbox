"""通用平台直播数据模型和解析辅助函数。"""

from __future__ import annotations

import concurrent.futures
import ipaddress
import re
import socket
import threading
import time
from collections import OrderedDict
from dataclasses import dataclass
from typing import Iterable, Sequence
from urllib.parse import urlparse

import requests

_PCDN_HOST_MARKERS = ("mcdn", "mountaintoys.cn", "szbdyd.com", "pcdn", "bcache")
_SKIP_PROBE_HOSTS = ("example.com", "localhost", "127.0.0.1", "0.0.0.0")
_SPEED_CACHE_TTL_SECONDS = 300.0
_FAILED_PROBE_TTL_SECONDS = 20.0
_RTT_CACHE_LIMIT = 512
_PROBE_WORKERS = 6
_CACHE_LOCK = threading.Lock()
_VOD_SPEED_CACHE: dict[str, tuple[float, float]] = {}
_TCP_RTT_CACHE: OrderedDict[tuple[str, int], tuple[float, float]] = OrderedDict()
_PENDING_PROBES: dict[tuple[str, int], concurrent.futures.Future[float]] = {}
_PROBE_POOL = concurrent.futures.ThreadPoolExecutor(max_workers=_PROBE_WORKERS)


def is_pcdn_url(url: str) -> bool:
    try:
        host = (urlparse(url).hostname or "").lower()
    except ValueError:
        return False
    return any(marker in host for marker in _PCDN_HOST_MARKERS)


def _should_skip_probe(host: str) -> bool:
    lower = host.lower()
    return not lower or lower in _SKIP_PROBE_HOSTS or lower.endswith((".example", ".invalid", ".test", ".local"))


def _probe_vod_throughput(url: str, headers: dict[str, str], probe_bytes: int, timeout: float) -> float:
    host = (urlparse(url).hostname or "").lower()
    if _should_skip_probe(host):
        return 0.0
    now = time.monotonic()
    with _CACHE_LOCK:
        cached = _VOD_SPEED_CACHE.get(host)
        if cached and cached[0] > now:
            return cached[1]
    req_headers = {**headers, "Range": f"bytes=0-{max(1024, probe_bytes) - 1}"}
    start = time.monotonic()
    speed = 0.0
    try:
        with requests.get(url, headers=req_headers, stream=True, timeout=timeout) as resp:
            if resp.status_code in (200, 206):
                received = 0
                for chunk in resp.iter_content(chunk_size=32768):
                    if not chunk:
                        break
                    received += len(chunk)
                    if received >= probe_bytes:
                        break
                elapsed = max(0.01, time.monotonic() - start)
                if received > 0:
                    speed = received / elapsed
    except Exception:
        speed = 0.0
    with _CACHE_LOCK:
        _VOD_SPEED_CACHE[host] = (time.monotonic() + _SPEED_CACHE_TTL_SECONDS, speed)
    return speed


def rank_vod_urls_by_speed(
    urls: Iterable[str],
    headers: dict[str, str] | None = None,
    probe_bytes: int = 262144,
    timeout: float = 1.5,
) -> list[str]:
    """对短视频/点播候选地址按速度优先排序：官方 CDN 优先于 PCDN，同级按实测吞吐量降序。"""
    unique: list[str] = []
    seen: set[str] = set()
    for raw in urls:
        item = text(raw)
        if item and item not in seen:
            seen.add(item)
            unique.append(item)
    if len(unique) <= 1:
        return unique

    official = [u for u in unique if not is_pcdn_url(u)]
    pcdn = [u for u in unique if is_pcdn_url(u)]
    pool_to_probe = official if len(official) >= 2 else (pcdn if not official and len(pcdn) >= 2 else [])
    if not pool_to_probe:
        return [*official, *pcdn]

    req_headers = dict(headers or {})
    speeds: dict[str, float] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=min(4, len(pool_to_probe))) as pool:
        future_map = {
            pool.submit(_probe_vod_throughput, u, req_headers, probe_bytes, timeout): u
            for u in pool_to_probe
        }
        for future, u in future_map.items():
            try:
                speeds[u] = future.result()
            except Exception:
                speeds[u] = 0.0

    def sort_pool(items: list[str]) -> list[str]:
        return [
            u
            for _, u in sorted(
                enumerate(items),
                key=lambda pair: (-speeds.get(pair[1], 0.0), pair[0]),
            )
        ]

    if official:
        return [*sort_pool(official), *pcdn]
    return sort_pool(pcdn)


def _probe_endpoint(url: str) -> tuple[str, int] | None:
    try:
        parsed = urlparse(url)
        host = (parsed.hostname or "").lower()
        if parsed.scheme not in ("http", "https") or not host:
            return None
        if host == "localhost" or host.endswith((".localhost", ".example", ".invalid", ".test", ".local")):
            return None
        return host, parsed.port or (443 if parsed.scheme == "https" else 80)
    except ValueError:
        return None


def _probe_tcp_rtt_ms(endpoint: tuple[str, int], deadline: float) -> float:
    host, port = endpoint
    try:
        addresses = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
    except OSError:
        return float("inf")
    for family, kind, proto, _, address in addresses:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        if not ipaddress.ip_address(address[0]).is_global:
            continue
        try:
            with socket.socket(family, kind, proto) as sock:
                sock.settimeout(min(remaining, 0.25))
                started = time.monotonic()
                sock.connect(address)
                return (time.monotonic() - started) * 1_000
        except OSError:
            continue
    return float("inf")


def _cached_probe(endpoint: tuple[str, int], deadline: float) -> float | concurrent.futures.Future[float] | None:
    with _CACHE_LOCK:
        cached = _TCP_RTT_CACHE.get(endpoint)
        if cached is not None and cached[0] > time.monotonic():
            _TCP_RTT_CACHE.move_to_end(endpoint)
            return cached[1]
        pending = _PENDING_PROBES.get(endpoint)
        if pending is not None:
            return pending
        if len(_PENDING_PROBES) >= _PROBE_WORKERS:
            return None
        pending = _PROBE_POOL.submit(_probe_tcp_rtt_ms, endpoint, deadline)
        _PENDING_PROBES[endpoint] = pending

    def complete(future: concurrent.futures.Future[float]) -> None:
        try:
            rtt = future.result()
        except Exception:
            rtt = float("inf")
        ttl = _FAILED_PROBE_TTL_SECONDS if rtt == float("inf") else _SPEED_CACHE_TTL_SECONDS
        with _CACHE_LOCK:
            _PENDING_PROBES.pop(endpoint, None)
            _TCP_RTT_CACHE[endpoint] = (time.monotonic() + ttl, rtt)
            _TCP_RTT_CACHE.move_to_end(endpoint)
            if len(_TCP_RTT_CACHE) > _RTT_CACHE_LIMIT:
                _TCP_RTT_CACHE.popitem(last=False)

    pending.add_done_callback(complete)
    return pending


def rank_live_candidates_by_speed(
    candidates: Sequence[LiveStreamCandidate],
    timeout: float = 0.8,
) -> tuple[LiveStreamCandidate, ...]:
    """Use server TCP reachability as a hint while retaining every candidate."""
    items = tuple(candidates)
    if len(items) <= 1:
        return items

    deadline = time.monotonic() + timeout
    endpoints = {item.url: _probe_endpoint(item.url) for item in items}
    probes = {
        endpoint: _cached_probe(endpoint, deadline)
        for endpoint in dict.fromkeys(endpoints.values()) if endpoint is not None
    }
    futures = [probe for probe in probes.values() if isinstance(probe, concurrent.futures.Future)]
    concurrent.futures.wait(futures, timeout=max(0, deadline - time.monotonic()))

    def quality_rank(cdn: str) -> int:
        label = (cdn or "").strip()
        if "原画" in label:
            return 0
        if "蓝光" in label:
            return 1
        if "超清" in label or "1080" in label:
            return 2
        if "高清" in label or "720" in label:
            return 3
        if "标清" in label or "流畅" in label or "480" in label:
            return 4
        return 0

    def sort_key(item: LiveStreamCandidate) -> tuple[int, int, bool, int, bool, float]:
        probe = probes.get(endpoints[item.url])
        if isinstance(probe, concurrent.futures.Future):
            if probe.done():
                try:
                    probe = probe.result()
                except Exception:
                    probe = float("inf")
            else:
                probe = None
        reachability = 1 if probe is None else 2 if probe == float("inf") else 0
        rtt = probe if isinstance(probe, (int, float)) and probe != float("inf") else 0.0
        rtt_bucket = int(rtt / 0.03) if reachability == 0 else 9999
        is_backup = "备线" in (item.cdn or "")
        return reachability, quality_rank(item.cdn), is_pcdn_url(item.url), rtt_bucket, is_backup, rtt

    return tuple(sorted(items, key=sort_key))

class PlatformResolverError(RuntimeError):
    """平台接口、风控或直播状态异常。"""


@dataclass(frozen=True)
class LiveParentCategory:
    id: str
    name: str
    cover: str = ""


@dataclass(frozen=True)
class LiveCategory:
    id: str
    name: str
    parent_id: str
    parent_name: str
    cover: str = ""


@dataclass(frozen=True)
class LiveRoom:
    room_id: str
    title: str
    anchor: str
    cover: str
    online: int
    category_id: str
    category_name: str


@dataclass(frozen=True)
class LiveRoomsPage:
    rooms: tuple[LiveRoom, ...]
    page_count: int


@dataclass(frozen=True)
class LiveStreamCandidate:
    cdn: str
    url: str
    protocol: str


@dataclass(frozen=True)
class ResolvedLiveStream:
    room_id: str
    title: str
    anchor: str
    quality: str
    candidates: tuple[LiveStreamCandidate, ...]
    headers: dict[str, str]
    is_loop: bool = False

    @property
    def url(self) -> str:
        return self.candidates[0].url

    @property
    def protocol(self) -> str:
        return self.candidates[0].protocol


def text(value: object, fallback: str = "") -> str:
    if value is None:
        return fallback
    result = str(value).strip()
    return result or fallback


def positive_int(value: object, fallback: int = 0) -> int:
    try:
        result = int(value or 0)
    except (TypeError, ValueError):
        return fallback
    return result if result > 0 else fallback


def infer_protocol(url: str) -> str:
    lower = url.lower()
    if ".m3u8" in lower or "hls" in lower:
        return "hls"
    if ".flv" in lower:
        return "flv"
    if lower.startswith("rtmp://"):
        return "rtmp"
    return "http"


def unique_candidates(items: Iterable[LiveStreamCandidate]) -> tuple[LiveStreamCandidate, ...]:
    result: list[LiveStreamCandidate] = []
    seen: set[str] = set()
    for item in items:
        url = text(item.url)
        if not url or url in seen:
            continue
        seen.add(url)
        result.append(
            LiveStreamCandidate(
                cdn=text(item.cdn, "默认"),
                url=url,
                protocol=text(item.protocol, infer_protocol(url)),
            ),
        )
    return tuple(result)


def parse_room_input(value: str, hosts: tuple[str, ...], pattern: str = r"[A-Za-z0-9_-]+") -> str:
    raw = text(value)
    if not raw:
        raise PlatformResolverError("直播间号不能为空")
    parsed = urlparse(raw)
    if parsed.scheme and parsed.netloc:
        if parsed.netloc.lower().split(":", 1)[0] not in hosts:
            raise PlatformResolverError("直播间链接不属于当前平台")
        path_parts = [part for part in parsed.path.split("/") if part]
        if path_parts:
            raw = path_parts[-1]
    if not re.fullmatch(pattern, raw):
        raise PlatformResolverError("直播间号格式无效")
    return raw
