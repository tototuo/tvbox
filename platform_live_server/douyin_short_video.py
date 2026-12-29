"""抖音推荐短视频：首页推荐流、直链播放与评论区（免登录，使用纯 Python a_bogus 签名）。"""

from __future__ import annotations

import datetime
import json
import secrets
import string
import threading
import time
from collections import OrderedDict
from typing import Any
from urllib.parse import quote, urlencode

import requests

from douyin_sign import get_a_bogus
from platform_common import PlatformResolverError
from short_video_base import ShortVideoProvider

USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
)
REFERER = "https://www.douyin.com/"
DEFAULT_TTWID = (
    "1%7CB1qls3GdnZhUov9o2NxOMxxYS2ff6OSvEWbv0ytbES4%7C1680522049%7C"
    "280d802d6d478e3e78d0c807f7c487e7ffec0ae4e5fdd6a0fe74c3c6af149511"
)
_ALPHABET = string.ascii_letters + string.digits + "-_"


def _format_count(value: Any) -> str:
    try:
        n = int(value)
    except (TypeError, ValueError):
        return ""
    if n <= 0:
        return ""
    if n >= 10_000:
        return f"{n / 10_000:.1f}万"
    return str(n)


def _format_time(ts: Any) -> str:
    try:
        val = int(ts)
        if val <= 0:
            return ""
        return datetime.datetime.fromtimestamp(val).strftime("%m-%d %H:%M")
    except (TypeError, ValueError, OSError):
        return ""


def _pick_play_urls(video_obj: dict[str, Any]) -> list[str]:
    candidates: list[str] = []
    play_addr = video_obj.get("play_addr") if isinstance(video_obj.get("play_addr"), dict) else {}
    for u in play_addr.get("url_list") or []:
        s = str(u or "").strip()
        if s and s not in candidates:
            candidates.append(s)
    # 优先把 www.douyin.com/aweme/v1/play/ 放在最前（实测携带 Referer 稳定返回 206 video/mp4）
    candidates.sort(key=lambda u: 0 if "/aweme/v1/play/" in u else 1)
    return candidates


class DouyinShortVideo(ShortVideoProvider):
    def __init__(self, timeout_seconds: int = 12, cookie: str = ""):
        self.timeout_seconds = timeout_seconds
        self._cookie = cookie.strip() or f"ttwid={DEFAULT_TTWID}"
        self.session = requests.Session()
        self.session.headers.update({"User-Agent": USER_AGENT, "Referer": REFERER})
        self._lock = threading.Lock()
        self._video_cache: OrderedDict[str, dict[str, Any]] = OrderedDict()

    @property
    def cookie(self) -> str:
        return self._cookie

    @cookie.setter
    def cookie(self, value: str) -> None:
        self._cookie = str(value or "").strip() or f"ttwid={DEFAULT_TTWID}"
        with self._lock:
            self._video_cache.clear()

    def _signed_get_json(self, path: str, extra: dict[str, str]) -> dict[str, Any]:
        ms_token = "".join(secrets.choice(_ALPHABET) for _ in range(107))
        params = {
            "device_platform": "webapp",
            "aid": "6383",
            "channel": "channel_pc_web",
            "pc_client_type": "1",
            "version_code": "170400",
            "version_name": "17.4.0",
            "cookie_enabled": "true",
            "screen_width": "1920",
            "screen_height": "1080",
            "browser_language": "zh-CN",
            "browser_platform": "Win32",
            "browser_name": "Chrome",
            "browser_version": "126.0.0.0",
            "browser_online": "true",
            "engine_name": "Blink",
            "engine_version": "126.0.0.0",
            "os_name": "Windows",
            "os_version": "10",
            "cpu_core_num": "16",
            "device_memory": "8",
            "platform": "PC",
            "downlink": "10",
            "effective_type": "4g",
            "round_trip_time": "50",
            "msToken": ms_token,
            **extra,
        }
        query = urlencode(params)
        ab = get_a_bogus(query, USER_AGENT)
        url = f"https://www.douyin.com{path}?{query}&a_bogus={quote(ab, safe='')}"
        try:
            response = self.session.get(
                url,
                headers={"User-Agent": USER_AGENT, "Referer": REFERER, "Cookie": self.cookie},
                timeout=self.timeout_seconds,
            )
            response.raise_for_status()
            payload = response.json()
        except (requests.RequestException, ValueError) as error:
            raise PlatformResolverError(f"抖音接口请求失败：{error}") from error
        if not isinstance(payload, dict):
            raise PlatformResolverError("抖音接口返回格式异常")
        return payload

    def _cache_put(self, aweme_id: str, play: dict[str, Any]) -> None:
        with self._lock:
            self._video_cache[aweme_id] = play
            self._video_cache.move_to_end(aweme_id)
            while len(self._video_cache) > 200:
                self._video_cache.popitem(last=False)

    def _cache_get(self, aweme_id: str) -> dict[str, Any] | None:
        with self._lock:
            return self._video_cache.get(aweme_id)

    def _parse_aweme(self, entry: dict[str, Any]) -> tuple[dict[str, str], dict[str, Any]] | None:
        aweme_id = str(entry.get("aweme_id") or "").strip()
        video_obj = entry.get("video") if isinstance(entry.get("video"), dict) else None
        if not aweme_id or not video_obj:
            return None
        # 跳过图文/广告/直播卡片
        if entry.get("images") or entry.get("is_ads") or entry.get("cell_room"):
            return None
        urls = _pick_play_urls(video_obj)
        if not urls:
            return None
        author = entry.get("author") if isinstance(entry.get("author"), dict) else {}
        stats = entry.get("statistics") if isinstance(entry.get("statistics"), dict) else {}
        cover_list = (video_obj.get("cover") or {}).get("url_list") if isinstance(video_obj.get("cover"), dict) else []
        cover = str(cover_list[0]).strip() if cover_list else ""
        likes_str = _format_count(stats.get("digg_count"))
        collect_str = _format_count(stats.get("collect_count"))
        duration_ms = int(video_obj.get("duration") or 0)
        duration_sec = max(0, duration_ms // 1000) if duration_ms > 1000 else max(0, duration_ms)
        duration_str = f"{duration_sec // 60:02d}:{duration_sec % 60:02d}" if duration_sec > 0 else ""
        create_ts = int(entry.get("create_time") or 0)
        publish_time = ""
        if create_ts > 0:
            now_tm = time.localtime()
            item_tm = time.localtime(create_ts)
            publish_time = time.strftime("%m-%d" if now_tm.tm_year == item_tm.tm_year else "%Y-%m-%d", item_tm)
        item = {
            "id": aweme_id,
            "xsecToken": "",
            "title": str(entry.get("desc") or "").strip() or "抖音视频",
            "author": str(author.get("nickname") or "").strip(),
            "cover": cover,
            "likes": likes_str,
            "duration": duration_str,
            "publishTime": publish_time,
        }
        play = {
            "url": urls[0],
            "backupUrls": urls[1:],
            "width": int(video_obj.get("width") or 0),
            "height": int(video_obj.get("height") or 0),
            "duration": int((video_obj.get("duration") or 0) / 1000),
            "headers": {"Referer": REFERER, "User-Agent": USER_AGENT},
            "liked": entry.get("user_digged") == 1,
            "collected": entry.get("collect_stat") == 1,
            "likedCount": likes_str,
            "collectedCount": collect_str,
        }
        return item, play

    def feed(self, cursor: str = "") -> dict[str, Any]:
        try:
            refresh_idx = max(1, int(cursor)) if cursor else 1
        except ValueError:
            refresh_idx = 1
        items: list[dict[str, str]] = []
        seen: set[str] = set()
        # 抖音单次 tab/feed 有时只返回 2~8 条，凑够至少 8 条可播视频减少前端频繁翻页
        for attempt in range(3):
            payload = self._signed_get_json(
                "/aweme/v1/web/tab/feed/",
                {
                    "tag_id": "",
                    "share_aweme_id": "",
                    "live_insert_type": "",
                    "count": "12",
                    "refresh_index": str(refresh_idx + attempt),
                    "video_type_select": "1",
                    "aweme_pc_rec_raw_data": json.dumps({"is_client": False}, separators=(",", ":")),
                    "globalwid": "",
                    "pull_type": "0",
                    "min_window": "0",
                    "free_right": "0",
                    "ug_source": "",
                    "creative_id": "",
                },
            )
            aweme_list = payload.get("aweme_list") if isinstance(payload.get("aweme_list"), list) else []
            for entry in aweme_list:
                if not isinstance(entry, dict):
                    continue
                parsed = self._parse_aweme(entry)
                if not parsed:
                    continue
                item, play = parsed
                if item["id"] in seen:
                    continue
                seen.add(item["id"])
                self._cache_put(item["id"], play)
                items.append(item)
            if len(items) >= 8:
                break
        return {"items": items, "cursor": str(refresh_idx + 3)}

    def search(self, keyword: str, cursor: str = "") -> dict[str, Any]:
        """按关键词搜索抖音视频。"""
        clean = keyword.strip()
        if not clean:
            return {"items": [], "cursor": ""}
        try:
            offset = max(0, int(cursor.strip() or "0"))
        except ValueError:
            offset = 0
        payload = self._signed_get_json(
            "/aweme/v1/web/search/item/",
            {
                "search_channel": "aweme_video_web",
                "enable_history": "1",
                "keyword": clean,
                "search_source": "normal_search",
                "query_correct_type": "1",
                "is_filter_search": "0",
                "from_group_id": "",
                "offset": str(offset),
                "count": "15",
            },
        )
        raw_list = payload.get("data")
        if not isinstance(raw_list, list):
            raw_list = []
        items: list[dict[str, str]] = []
        for entry in raw_list:
            if not isinstance(entry, dict):
                continue
            aweme = entry.get("aweme_info") if isinstance(entry.get("aweme_info"), dict) else entry
            parsed = self._parse_aweme(aweme)
            if parsed is None:
                continue
            item, play = parsed
            self._cache_put(item["id"], play)
            items.append(item)
        has_more = bool(payload.get("has_more"))
        next_cursor = str(payload.get("cursor") or (offset + len(raw_list))) if has_more and items else ""
        return {"items": items, "cursor": next_cursor}

    def video(self, item_id: str, token: str = "") -> dict[str, Any]:
        aweme_id = item_id.strip()
        if not aweme_id:
            raise PlatformResolverError("缺少抖音视频 ID")
        cached = self._cache_get(aweme_id)
        if cached is not None:
            return cached
        payload = self._signed_get_json("/aweme/v1/web/aweme/detail/", {"aweme_id": aweme_id})
        detail = payload.get("aweme_detail") if isinstance(payload.get("aweme_detail"), dict) else None
        if not detail:
            raise PlatformResolverError("抖音视频详情获取失败")
        parsed = self._parse_aweme(detail)
        if not parsed:
            raise PlatformResolverError("该抖音作品暂无可播放视频")
        _, play = parsed
        self._cache_put(aweme_id, play)
        return play

    def comments(self, item_id: str, token: str = "", cursor: str = "") -> dict[str, Any]:
        aweme_id = item_id.strip()
        if not aweme_id:
            return {"comments": [], "cursor": "", "hasMore": False}
        cur = cursor.strip() if cursor.strip().isdigit() else "0"
        payload = self._signed_get_json(
            "/aweme/v1/web/comment/list/",
            {"aweme_id": aweme_id, "cursor": cur, "count": "15", "item_type": "0"},
        )
        raw_comments = payload.get("comments") if isinstance(payload.get("comments"), list) else []
        comments: list[dict[str, Any]] = []
        for entry in raw_comments:
            if not isinstance(entry, dict):
                continue
            text_val = str(entry.get("text") or "").strip()
            if not text_val:
                continue
            user = entry.get("user") if isinstance(entry.get("user"), dict) else {}
            comments.append(
                {
                    "id": str(entry.get("cid") or ""),
                    "user": str(user.get("nickname") or "").strip(),
                    "content": text_val,
                    "likes": _format_count(entry.get("digg_count")),
                    "time": _format_time(entry.get("create_time")),
                    "location": str(entry.get("ip_label") or "").strip(),
                    "replyCount": _format_count(entry.get("reply_comment_total")),
                    "replies": [],
                }
            )
        next_cursor = str(payload.get("cursor") or "")
        has_more = bool(payload.get("has_more")) and bool(raw_comments)
        return {"comments": comments, "cursor": next_cursor, "hasMore": has_more}
