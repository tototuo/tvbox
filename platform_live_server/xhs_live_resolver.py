"""小红书直播解析器与实时弹幕桥接（复用服务端已保存的小红书 Cookie 与 Spider_XHS）。"""

from __future__ import annotations

import asyncio
import json
import os
import re
import sys
import threading
import uuid
from pathlib import Path
from typing import Any, Callable

from platform_common import (
    LiveCategory,
    LiveParentCategory,
    LiveRoom,
    LiveRoomsPage,
    LiveStreamCandidate,
    PlatformResolverError,
    ResolvedLiveStream,
)

DEFAULT_SPIDER_PATH = Path.home() / "Software" / "spider_xhs"
LIVE_HEADERS = {
    "Referer": "https://www.xiaohongshu.com/",
    "User-Agent": (
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    ),
}
ROOM_ID_RE = re.compile(r"(\d{10,24})")
_XHS_LIVE_PATCHED = False


def parse_room_id(room_input: str) -> str:
    raw = str(room_input or "").strip()
    if not raw:
        raise PlatformResolverError("请输入小红书直播间房间号")
    match = ROOM_ID_RE.search(raw)
    if match:
        return match.group(1)
    raise PlatformResolverError("无法识别小红书直播间房间号")


def _extract_online(room_info: dict[str, Any]) -> int:
    for key in ("display_count", "member_count", "uv"):
        val = room_info.get(key)
        try:
            n = int(val)
            if n > 0:
                return n
        except (TypeError, ValueError):
            continue
    return 0


def _parse_pull_candidates(pull_config_raw: Any) -> tuple[str, list[LiveStreamCandidate]]:
    if isinstance(pull_config_raw, str):
        try:
            pull_config = json.loads(pull_config_raw)
        except ValueError:
            pull_config = {}
    elif isinstance(pull_config_raw, dict):
        pull_config = pull_config_raw
    else:
        pull_config = {}
    streams = pull_config.get("streams") if isinstance(pull_config.get("streams"), list) else []
    if not streams:
        return "", []

    # 优先选择 H.264 FLV 原画流（Android TV ExoPlayer 兼容性最好），其次按码率降序
    def _rank(entry: dict[str, Any]) -> tuple[int, int]:
        qtype = str(entry.get("quality_type") or "").upper()
        is_h264_flv = 1 if qtype == "FLV" else 0
        try:
            bitrate = int(entry.get("max_bitrate") or 0)
        except (TypeError, ValueError):
            bitrate = 0
        return (is_h264_flv, bitrate)

    sorted_streams = sorted([s for s in streams if isinstance(s, dict)], key=_rank, reverse=True)
    quality = str(sorted_streams[0].get("quality_type_name") or sorted_streams[0].get("quality_type") or "原画").strip()
    candidates: list[LiveStreamCandidate] = []
    seen_urls: set[str] = set()
    for idx, entry in enumerate(sorted_streams):
        qname = str(entry.get("quality_type_name") or entry.get("quality_type") or f"线路{idx + 1}").strip()
        urls: list[tuple[str, str]] = []
        master = str(entry.get("master_url") or "").strip()
        if master:
            urls.append((f"{qname}-主线", master))
        for b_idx, backup in enumerate(entry.get("backup_urls") or [], start=1):
            b_url = str(backup or "").strip()
            if b_url:
                urls.append((f"{qname}-备线{b_idx}", b_url))
        for label, url in urls:
            if url in seen_urls:
                continue
            seen_urls.add(url)
            protocol = "hls" if ".m3u8" in url.lower() else "flv"
            candidates.append(LiveStreamCandidate(cdn=label, url=url, protocol=protocol))
    return quality, candidates


class XhsLiveResolver:
    site_id = "xhs"
    site_name = "小红书"
    description = "热门直播广场、原画播放与实时弹幕"

    def __init__(self, cookie_path: Path, spider_path: Path | None = None):
        self.cookie_path = cookie_path
        self.spider_path = Path(
            os.environ.get("TVBOX_SPIDER_XHS_PATH") or spider_path or DEFAULT_SPIDER_PATH
        ).expanduser()
        self._lock = threading.RLock()
        self._auth = None
        self._api = None
        self._cookie_mtime: float = -1.0

    def normalize_room_id(self, value: str) -> str:
        return parse_room_id(value)

    @property
    def installed(self) -> bool:
        return (self.spider_path / "apis" / "xhs_live.py").exists()

    def _load_modules(self):
        global _XHS_LIVE_PATCHED
        if not self.installed:
            raise PlatformResolverError("服务端未安装 Spider_XHS 直播模块，小红书直播不可用")
        path = str(self.spider_path)
        if path not in sys.path:
            sys.path.insert(0, path)
        from xhs_utils.xhs_pc import XHSPcAuth
        from xhs_utils.xhs_pc import params as pc_params
        from apis import xhs_live

        if not _XHS_LIVE_PATCHED:
            orig_build = pc_params.build_pc_live_headers

            def _safe_build(headers, cookies, method="GET"):
                clean = dict(headers)
                clean.pop("x-b3-traceid", None)
                return orig_build(clean, cookies, method=method)

            xhs_live.build_pc_live_headers = _safe_build
            _XHS_LIVE_PATCHED = True
        return XHSPcAuth, xhs_live

    def _saved_cookie(self) -> tuple[str, float]:
        try:
            stat = self.cookie_path.stat()
            return self.cookie_path.read_text(encoding="utf-8").strip(), stat.st_mtime
        except OSError:
            return "", -1.0

    def _ensure_api(self):
        with self._lock:
            cookie, mtime = self._saved_cookie()
            if not cookie:
                self._auth = None
                self._api = None
                raise PlatformResolverError("请先在「短视频 → 账号管理」中扫码登录小红书")
            if self._api is not None and mtime == self._cookie_mtime:
                return self._auth, self._api
            XHSPcAuth, xhs_live = self._load_modules()
            try:
                auth = XHSPcAuth.from_cookie(cookie)
            except Exception as error:
                raise PlatformResolverError(f"小红书登录态初始化失败，请重新扫码：{error}") from error
            self._auth = auth
            self._api = xhs_live.XHSLiveAPI(auth)
            self._cookie_mtime = mtime
            return self._auth, self._api

    def get_category_tree(self) -> tuple[tuple[LiveParentCategory, ...], tuple[LiveCategory, ...]]:
        parent = LiveParentCategory(id="xhs", name="小红书")
        categories: list[LiveCategory] = []
        try:
            _, api = self._ensure_api()
            with self._lock:
                payload = api._live_get("/api/sns/red/live/web/feed/category", {"source": 13})  # noqa: SLF001
            raw_cats = ((payload.get("data") or {}).get("categories")) if isinstance(payload, dict) else None
            if isinstance(raw_cats, list):
                for entry in raw_cats:
                    if not isinstance(entry, dict):
                        continue
                    cid = str(entry.get("id", "")).strip()
                    name = str(entry.get("desc") or "").strip()
                    if cid and name:
                        categories.append(LiveCategory(id=cid, name=name, parent_id="xhs", parent_name="小红书"))
        except Exception:
            pass
        if not categories:
            categories = [
                LiveCategory(id="0", name="全部", parent_id="xhs", parent_name="小红书"),
                LiveCategory(id="1", name="游戏", parent_id="xhs", parent_name="小红书"),
                LiveCategory(id="2", name="才艺颜值", parent_id="xhs", parent_name="小红书"),
                LiveCategory(id="3", name="生活分享", parent_id="xhs", parent_name="小红书"),
                LiveCategory(id="4", name="兴趣手工", parent_id="xhs", parent_name="小红书"),
                LiveCategory(id="5", name="科技财经", parent_id="xhs", parent_name="小红书"),
                LiveCategory(id="6", name="运动户外", parent_id="xhs", parent_name="小红书"),
            ]
        return (parent,), tuple(categories)

    def get_category_rooms(self, category_id: str = "", page: int = 1) -> LiveRoomsPage:
        page = max(1, int(page))
        _, api = self._ensure_api()
        cat = "" if category_id in ("", "0", "recommend") else category_id
        with self._lock:
            payload = api.square_feed(category=cat, size=27)
        if not isinstance(payload, dict) or not payload.get("success"):
            msg = payload.get("msg") if isinstance(payload, dict) else "响应异常"
            raise PlatformResolverError(f"小红书直播列表获取失败：{msg}")
        feeds = ((payload.get("data") or {}).get("feeds")) or []
        rooms: list[LiveRoom] = []
        seen: set[str] = set()
        for entry in feeds:
            if not isinstance(entry, dict):
                continue
            live = entry.get("live") if isinstance(entry.get("live"), dict) else None
            if not live:
                continue
            room_info = live.get("t_room_info") if isinstance(live.get("t_room_info"), dict) else {}
            host_info = live.get("t_live_host_info") if isinstance(live.get("t_live_host_info"), dict) else {}
            room_id = str(room_info.get("room_id") or "").strip()
            if not room_id or room_id in seen:
                continue
            seen.add(room_id)
            title = str(room_info.get("name") or "").strip() or f"小红书直播 {room_id}"
            anchor = str(host_info.get("nickname") or "").strip() or "小红书主播"
            cover = str(room_info.get("cover") or "").strip()
            rooms.append(
                LiveRoom(
                    room_id=room_id,
                    title=title,
                    anchor=anchor,
                    cover=cover,
                    online=_extract_online(room_info),
                    category_id=category_id or "0",
                    category_name="",
                )
            )
        rooms.sort(key=lambda room: room.online, reverse=True)
        # 小红书 squarefeed 每次请求都会返回一批新房间，支持持续加载更多（上限 20 页）
        page_count = min(page + 1, 20) if rooms else page
        return LiveRoomsPage(rooms=tuple(rooms), page_count=page_count)

    def resolve(self, room_input: str) -> ResolvedLiveStream:
        room_id = parse_room_id(room_input)
        _, api = self._ensure_api()
        with self._lock:
            payload = api.current_room_info(room_id)
        data = payload.get("data") if isinstance(payload, dict) else None
        if not isinstance(data, dict):
            raise PlatformResolverError("小红书直播间信息获取失败")
        room_info = data.get("room_info") if isinstance(data.get("room_info"), dict) else {}
        host_info = data.get("host_info") if isinstance(data.get("host_info"), dict) else {}
        status = int(room_info.get("status") or 0)
        quality, candidates = _parse_pull_candidates(room_info.get("pull_config"))
        if status != 2 or not candidates:
            raise PlatformResolverError("小红书主播当前未开播或暂无可用直播流")
        title = str(room_info.get("room_title") or "").strip() or f"小红书直播 {room_id}"
        anchor = str(host_info.get("nick_name") or "").strip() or "小红书主播"
        return ResolvedLiveStream(
            room_id=room_id,
            title=title,
            anchor=anchor,
            quality=quality or "原画",
            candidates=tuple(candidates),
            headers=dict(LIVE_HEADERS),
            is_loop=False,
        )

    def get_room_status(self, room_input: str) -> dict[str, object]:
        room_id = parse_room_id(room_input)
        _, api = self._ensure_api()
        with self._lock:
            payload = api.current_room_info(room_id)
        data = payload.get("data") if isinstance(payload, dict) else None
        if not isinstance(data, dict):
            return {"live": None}
        room_info = data.get("room_info") if isinstance(data.get("room_info"), dict) else {}
        host_info = data.get("host_info") if isinstance(data.get("host_info"), dict) else {}
        return {
            "live": int(room_info.get("status") or 0) == 2,
            "title": str(room_info.get("room_title") or "").strip(),
            "anchor": str(host_info.get("nick_name") or "").strip(),
            "cover": str(room_info.get("room_cover") or "").strip(),
            "online": _extract_online(room_info),
        }

    def stream_danmaku(self, room_input: str, emit: Callable[[str, str], bool]) -> None:
        """连接小红书直播间 WebSocket，把实时评论通过 emit(sender, text) 推出；emit 返回 False 时停止。"""
        room_id = parse_room_id(room_input)
        auth, api = self._ensure_api()
        _, xhs_live = self._load_modules()

        # 先推送最近几条历史评论，进房立刻看到弹幕
        seen_ids: set[str] = set()
        try:
            with self._lock:
                recent = api.join_comment_info(room_id)
            rdata = recent.get("data") if isinstance(recent, dict) else {}
            msgs = list(rdata.get("chat_msgs") or []) + list(rdata.get("chat_msgs_part2") or [])
            for item in msgs[-8:]:
                if not isinstance(item, dict):
                    continue
                cid = str(item.get("comment_id") or "")
                text = str(item.get("msg") or "").strip()
                sender = str(item.get("nick_name") or "").strip()
                if cid:
                    seen_ids.add(cid)
                if text and not emit(sender, text):
                    return
        except Exception:
            pass

        # 确保 WebSocket 登录 token 就绪
        with self._lock:
            ws = xhs_live.XHSWebSocket.from_auth_storage(auth)
            if not ws.sid:
                api.get_celestial_lt()
                ws = xhs_live.XHSWebSocket.from_auth_storage(auth)
        if not ws.device_id:
            ws.device_id = uuid.uuid4().hex
        if not ws.fingerprint:
            ws.fingerprint = uuid.uuid4().hex

        async def _run() -> None:
            await ws.connect(room_id=room_id)
            hb_task = asyncio.create_task(_heartbeat(ws))
            try:
                async for frame in ws.events():
                    room_evts = (frame.get("decoded") or {}).get("room")
                    if not room_evts:
                        continue
                    for evt in room_evts:
                        cd = (evt.get("payload") or {}).get("customData")
                        if not isinstance(cd, dict) or cd.get("type") != "text":
                            continue
                        cid = str(cd.get("commentId") or "")
                        if cid and cid in seen_ids:
                            continue
                        if cid:
                            seen_ids.add(cid)
                            if len(seen_ids) > 400:
                                seen_ids.clear()
                        profile = cd.get("profile") if isinstance(cd.get("profile"), dict) else {}
                        sender = str(profile.get("nickname") or "").strip()
                        text = str(cd.get("desc") or cd.get("msg") or cd.get("content") or cd.get("text") or "").strip()
                        if text and not emit(sender, text):
                            return
            finally:
                hb_task.cancel()
                await ws.close()

        async def _heartbeat(client) -> None:
            while True:
                await asyncio.sleep(20)
                await client.send_transport_heartbeat()

        asyncio.run(_run())
