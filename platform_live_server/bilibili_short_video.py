"""B站推荐视频流：首页推荐、MP4 播放地址与评论区（复用已保存的 B站 Cookie）。"""

from __future__ import annotations

import datetime
import os
import xml.etree.ElementTree as ET
import zlib
from pathlib import Path
from typing import Any

import requests

from platform_common import PlatformResolverError, rank_vod_urls_by_speed
from short_video_base import ShortVideoProvider

USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
)
REFERER = "https://www.bilibili.com/"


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


class BilibiliShortVideo(ShortVideoProvider):
    def __init__(self, cookie_path: Path, timeout_seconds: int = 12):
        self.cookie_path = cookie_path
        self.timeout_seconds = timeout_seconds
        self.session = requests.Session()
        self.session.headers.update({"User-Agent": USER_AGENT, "Referer": REFERER})
        self._default_fav_cache: dict[str, str] = {}
        self._buvid_cookie: str = ""

    def _cookie(self) -> str:
        try:
            saved = self.cookie_path.read_text(encoding="utf-8").strip()
            if saved:
                return saved
        except FileNotFoundError:
            pass
        return os.environ.get("TVBOX_PLATFORM_LIVE_BILIBILI_COOKIE", "").strip()

    def _ensure_buvid_cookie(self) -> str:
        if self._buvid_cookie:
            return self._buvid_cookie
        try:
            resp = self.session.get(
                "https://api.bilibili.com/x/frontend/finger/spi",
                headers={"User-Agent": USER_AGENT, "Referer": REFERER},
                timeout=self.timeout_seconds,
            )
            data = (resp.json() or {}).get("data") or {}
            b3 = str(data.get("b_3") or "").strip()
            b4 = str(data.get("b_4") or "").strip()
            parts = []
            if b3:
                parts.append(f"buvid3={b3}")
            if b4:
                parts.append(f"buvid4={b4}")
            self._buvid_cookie = "; ".join(parts)
        except Exception:
            self._buvid_cookie = ""
        return self._buvid_cookie

    def _headers(self, referer: str = REFERER) -> dict[str, str]:
        headers = {"User-Agent": USER_AGENT, "Referer": referer}
        cookie = self._cookie()
        buvid = self._ensure_buvid_cookie()
        if cookie and buvid and "buvid3=" not in cookie:
            cookie = f"{cookie}; {buvid}"
        elif not cookie and buvid:
            cookie = buvid
        if cookie:
            headers["Cookie"] = cookie
        return headers

    def _cookie_value(self, key: str) -> str:
        for part in self._cookie().split(";"):
            name, _, value = part.strip().partition("=")
            if name == key and value.strip():
                return value.strip()
        return ""

    def _csrf(self) -> str:
        return self._cookie_value("bili_jct")

    def _get_json(self, url: str, params: dict[str, Any] | None = None, referer: str = REFERER) -> dict[str, Any]:
        try:
            response = self.session.get(
                url,
                params=params,
                headers=self._headers(referer=referer),
                timeout=self.timeout_seconds,
            )
            response.raise_for_status()
            payload = response.json()
        except (requests.RequestException, ValueError) as error:
            raise PlatformResolverError(f"B站推荐接口失败：{error}") from error
        if not isinstance(payload, dict):
            raise PlatformResolverError("B站推荐接口返回格式异常")
        if int(payload.get("code", 0) or 0) != 0:
            raise PlatformResolverError(f"B站接口错误：{payload.get('message') or payload.get('code')}")
        return payload

    def feed(self, cursor: str = "") -> dict[str, Any]:
        try:
            fresh_idx = max(1, int(cursor)) if cursor else 1
        except ValueError:
            fresh_idx = 1
        payload = self._get_json(
            "https://api.bilibili.com/x/web-interface/wbi/index/top/feed/rcmd",
            params={"fresh_type": 3, "ps": 15, "fresh_idx": fresh_idx},
        )
        raw_items = (payload.get("data") or {}).get("item") or []
        items: list[dict[str, str]] = []
        for entry in raw_items:
            if not isinstance(entry, dict):
                continue
            bvid = str(entry.get("bvid") or "").strip()
            aid = entry.get("id") or ""
            cid = entry.get("cid") or ""
            if not bvid or not cid:
                continue
            owner = entry.get("owner") if isinstance(entry.get("owner"), dict) else {}
            stat = entry.get("stat") if isinstance(entry.get("stat"), dict) else {}
            cover = str(entry.get("pic") or "").strip()
            if cover.startswith("//"):
                cover = "https:" + cover
            items.append(
                {
                    "id": bvid,
                    "xsecToken": f"{aid}:{cid}",
                    "title": str(entry.get("title") or "").strip(),
                    "author": str(owner.get("name") or "").strip(),
                    "authorId": str(owner.get("mid") or "").strip(),
                    "cover": cover,
                    "likes": _format_count(stat.get("like")),
                }
            )
        return {"items": items, "cursor": str(fresh_idx + 1)}

    def _split_token(self, bvid: str, token: str) -> tuple[str, str]:
        aid, cid = "", ""
        if ":" in token:
            aid, cid = token.split(":", 1)
        if aid and cid:
            return aid.strip(), cid.strip()
        view = self._get_json(
            "https://api.bilibili.com/x/web-interface/view",
            params={"bvid": bvid},
        )
        data = view.get("data") if isinstance(view.get("data"), dict) else {}
        return str(data.get("aid") or ""), str(data.get("cid") or "")

    def video(self, bvid: str, token: str = "") -> dict[str, Any]:
        bvid = bvid.strip()
        if not bvid:
            raise PlatformResolverError("缺少 B站视频 BV 号")
        aid, cid = self._split_token(bvid, token)
        if not cid:
            raise PlatformResolverError("未能获取 B站视频 cid")
        referer = f"https://www.bilibili.com/video/{bvid}/"
        # 优先拿 1080P/720P 单文件 MP4（ExoPlayer 直接起播，无需分离音视频流）
        durl: list[dict[str, Any]] = []
        data: dict[str, Any] = {}
        for extra in (
            {"qn": 80, "fnval": 1},
            {"qn": 80, "fnval": 1, "platform": "html5", "high_quality": 1},
        ):
            params = {"bvid": bvid, "cid": cid, **extra}
            try:
                payload = self._get_json(
                    "https://api.bilibili.com/x/player/wbi/playurl",
                    params=params,
                    referer=referer,
                )
                data = payload.get("data") if isinstance(payload.get("data"), dict) else {}
                raw_durl = data.get("durl") if isinstance(data.get("durl"), list) else []
                if raw_durl and raw_durl[0].get("url"):
                    durl = raw_durl
                    break
            except PlatformResolverError:
                continue
        if not durl:
            raise PlatformResolverError("B站未返回可播放视频地址")
        first = durl[0]
        raw_url = str(first.get("url") or "").strip()
        raw_backups = [str(u).strip() for u in (first.get("backup_url") or []) if str(u).strip()]
        play_headers = {"Referer": referer, "User-Agent": USER_AGENT}
        ranked_urls = rank_vod_urls_by_speed([raw_url, *raw_backups], headers=play_headers)
        url = ranked_urls[0] if ranked_urls else raw_url
        backups = ranked_urls[1:] if len(ranked_urls) > 1 else []
        duration = int((data.get("timelength") or 0) / 1000)
        liked, collected, coined = self._archive_relation(bvid, referer)
        return {
            "url": url,
            "backupUrls": backups,
            "width": 0,
            "height": 0,
            "duration": duration,
            "headers": play_headers,
            "liked": liked,
            "collected": collected,
            "coined": coined,
            "likedCount": "",
            "collectedCount": "",
        }

    def _archive_relation(self, bvid: str, referer: str) -> tuple[bool, bool, bool]:
        if not self._csrf():
            return False, False, False
        try:
            payload = self._get_json(
                "https://api.bilibili.com/x/web-interface/archive/relation",
                params={"bvid": bvid},
                referer=referer,
            )
            rel = payload.get("data") if isinstance(payload.get("data"), dict) else {}
            return bool(rel.get("like")), bool(rel.get("favorite")), int(rel.get("coin") or 0) > 0
        except PlatformResolverError:
            return False, False, False

    def comments(self, bvid: str, token: str = "", cursor: str = "") -> dict[str, Any]:
        bvid = bvid.strip()
        aid, _ = self._split_token(bvid, token)
        if not aid:
            return {"comments": [], "cursor": "", "hasMore": False}
        try:
            page = max(1, int(cursor)) if cursor else 1
        except ValueError:
            page = 1
        payload = self._get_json(
            "https://api.bilibili.com/x/v2/reply",
            params={"type": 1, "oid": aid, "sort": 2, "pn": page, "ps": 15},
        )
        data = payload.get("data") if isinstance(payload.get("data"), dict) else {}
        raw_replies = data.get("replies") if isinstance(data.get("replies"), list) else []
        comments: list[dict[str, Any]] = []
        for item in raw_replies:
            if not isinstance(item, dict):
                continue
            member = item.get("member") if isinstance(item.get("member"), dict) else {}
            content = item.get("content") if isinstance(item.get("content"), dict) else {}
            sub_list: list[dict[str, str]] = []
            for sub in (item.get("replies") or [])[:3]:
                if not isinstance(sub, dict):
                    continue
                sm = sub.get("member") if isinstance(sub.get("member"), dict) else {}
                sc = sub.get("content") if isinstance(sub.get("content"), dict) else {}
                sub_text = str(sc.get("message") or "").strip()
                if sub_text:
                    sub_list.append({"user": str(sm.get("uname") or "").strip(), "content": sub_text})
            text_val = str(content.get("message") or "").strip()
            if not text_val:
                continue
            comments.append(
                {
                    "id": str(item.get("rpid") or ""),
                    "user": str(member.get("uname") or "").strip(),
                    "content": text_val,
                    "likes": _format_count(item.get("like")),
                    "time": _format_time(item.get("ctime")),
                    "location": "",
                    "replyCount": _format_count(item.get("rcount")),
                    "replies": sub_list,
                }
            )
        page_info = data.get("page") if isinstance(data.get("page"), dict) else {}
        total_count = int(page_info.get("count") or 0)
        has_more = bool(raw_replies) and (page * 15 < total_count)
        return {"comments": comments, "cursor": str(page + 1), "hasMore": has_more}

    def report_history(self, bvid: str, token: str = "", progress: int = 0) -> dict[str, Any]:
        """上报播放进度到 B站官方历史记录（需已登录且 Cookie 含 bili_jct）。"""
        bvid = bvid.strip()
        csrf = self._csrf()
        if not bvid or not csrf:
            return {"reported": False}
        try:
            aid, cid = self._split_token(bvid, token)
        except PlatformResolverError:
            return {"reported": False}
        if not aid or not cid:
            return {"reported": False}
        referer = f"https://www.bilibili.com/video/{bvid}/"
        try:
            response = self.session.post(
                "https://api.bilibili.com/x/v2/history/report",
                data={
                    "aid": aid,
                    "cid": cid,
                    "progress": max(0, int(progress)),
                    "platform": "web",
                    "csrf": csrf,
                },
                headers=self._headers(referer=referer),
                timeout=self.timeout_seconds,
            )
            response.raise_for_status()
            payload = response.json()
            return {"reported": isinstance(payload, dict) and int(payload.get("code", -1) or 0) == 0}
        except (requests.RequestException, ValueError):
            return {"reported": False}

    def _default_fav_folder_id(self) -> str:
        uid = self._cookie_value("DedeUserID")
        if not uid:
            raise PlatformResolverError("请先登录 B站账号")
        cached = self._default_fav_cache.get(uid)
        if cached:
            return cached
        payload = self._get_json(
            "https://api.bilibili.com/x/v3/fav/folder/created/list-all",
            params={"up_mid": uid},
        )
        folders = ((payload.get("data") or {}).get("list")) or []
        if not folders or not isinstance(folders[0], dict) or not folders[0].get("id"):
            raise PlatformResolverError("未找到 B站默认收藏夹")
        fav_id = str(folders[0]["id"])
        self._default_fav_cache[uid] = fav_id
        return fav_id

    def _post_form(self, url: str, data: dict[str, Any], referer: str) -> dict[str, Any]:
        try:
            headers = self._headers(referer=referer)
            headers["Origin"] = "https://www.bilibili.com"
            response = self.session.post(
                url,
                data=data,
                headers=headers,
                timeout=self.timeout_seconds,
            )
            response.raise_for_status()
            payload = response.json()
        except (requests.RequestException, ValueError) as error:
            raise PlatformResolverError(f"B站操作请求失败：{error}") from error
        if not isinstance(payload, dict):
            raise PlatformResolverError("B站操作响应异常")
        return payload

    def interact(self, bvid: str, action: str, token: str = "") -> dict[str, Any]:
        """B站互动：like / unlike / collect / uncollect / triple（一键三连）。"""
        bvid = bvid.strip()
        csrf = self._csrf()
        if not bvid:
            raise PlatformResolverError("缺少 B站视频 BV 号")
        if not csrf:
            raise PlatformResolverError("请先在账号管理中登录 B站")
        referer = f"https://www.bilibili.com/video/{bvid}/"
        if action in ("like", "unlike"):
            payload = self._post_form(
                "https://api.bilibili.com/x/web-interface/archive/like",
                {"bvid": bvid, "like": 1 if action == "like" else 2, "csrf": csrf},
                referer,
            )
            code = int(payload.get("code", -1) or 0)
            # 65006 = 已赞过，65004 = 未赞过取消赞
            if code not in (0, 65006 if action == "like" else 65004):
                raise PlatformResolverError(f"B站点赞失败：{payload.get('message') or code}")
            return {"ok": True, "action": action}
        if action == "coin":
            payload = self._post_form(
                "https://api.bilibili.com/x/web-interface/coin/add",
                {"bvid": bvid, "multiply": 1, "select_like": 0, "csrf": csrf},
                referer,
            )
            code = int(payload.get("code", -1) or 0)
            # 34005 = 超过投币上限（已投过）
            if code not in (0, 34005):
                raise PlatformResolverError(f"B站投币失败：{payload.get('message') or code}")
            return {"ok": True, "action": "coin"}
        if action == "triple":
            payload = self._post_form(
                "https://api.bilibili.com/x/web-interface/archive/like/triple",
                {"bvid": bvid, "csrf": csrf},
                referer,
            )
            code = int(payload.get("code", -1) or 0)
            if code == 0:
                return {"ok": True, "action": "triple", "data": payload.get("data") or {}}
            # 若三连聚合接口触发风控，自动降级为分别执行点赞 + 投币 + 收藏
            self.interact(bvid, "like", token)
            try:
                self.interact(bvid, "coin", token)
            except PlatformResolverError:
                pass
            try:
                self.interact(bvid, "collect", token)
            except PlatformResolverError:
                pass
            return {"ok": True, "action": "triple"}
        if action in ("collect", "uncollect"):
            aid, _ = self._split_token(bvid, token)
            if not aid:
                raise PlatformResolverError("未能获取 B站视频 aid")
            fav_id = self._default_fav_folder_id()
            payload = self._post_form(
                "https://api.bilibili.com/x/v3/fav/resource/deal",
                {
                    "rid": aid,
                    "type": 2,
                    "add_media_ids": fav_id if action == "collect" else "",
                    "del_media_ids": fav_id if action == "uncollect" else "",
                    "csrf": csrf,
                },
                referer,
            )
            code = int(payload.get("code", -1) or 0)
            if code != 0:
                raise PlatformResolverError(f"B站收藏失败：{payload.get('message') or code}")
            return {"ok": True, "action": action}
        raise PlatformResolverError(f"不支持的 B站操作：{action}")

    def danmaku(self, bvid: str, token: str = "") -> dict[str, Any]:
        """拉取 B站视频 XML 时间轴弹幕，按时间升序返回。"""
        bvid = bvid.strip()
        if not bvid:
            return {"items": []}
        try:
            _, cid = self._split_token(bvid, token)
        except PlatformResolverError:
            return {"items": []}
        if not cid:
            return {"items": []}
        referer = f"https://www.bilibili.com/video/{bvid}/"
        try:
            response = self.session.get(
                f"https://comment.bilibili.com/{cid}.xml",
                headers=self._headers(referer=referer),
                timeout=self.timeout_seconds,
            )
            response.raise_for_status()
            raw = response.content
            if raw and not raw.lstrip().startswith(b"<"):
                raw = zlib.decompress(raw, -zlib.MAX_WBITS)
            root = ET.fromstring(raw.decode("utf-8", errors="ignore"))
        except (requests.RequestException, zlib.error, ET.ParseError):
            return {"items": []}

        items: list[dict[str, Any]] = []
        for node in root.findall("d"):
            text = (node.text or "").strip()
            p_attr = node.attrib.get("p", "")
            if not text or not p_attr:
                continue
            first = p_attr.split(",", 1)[0]
            try:
                time_ms = max(0, int(float(first) * 1000))
            except ValueError:
                continue
            items.append({"timeMs": time_ms, "text": text})
        items.sort(key=lambda entry: entry["timeMs"])
        return {"items": items[:2000]}

    def history_list(self, cursor: str = "") -> dict[str, Any]:
        """拉取 B站账号的官方观看历史列表（需已登录）。"""
        if not self._cookie_value("SESSDATA"):
            raise PlatformResolverError("请先在账号管理中登录 B站以查看观看历史")
        params: dict[str, Any] = {"type": "archive", "ps": 20}
        if ":" in cursor:
            max_id, view_at = cursor.split(":", 1)
            if max_id.strip().isdigit() and view_at.strip().isdigit():
                params["max"] = int(max_id.strip())
                params["view_at"] = int(view_at.strip())
                params["business"] = "archive"
        payload = self._get_json(
            "https://api.bilibili.com/x/web-interface/history/cursor",
            params=params,
        )
        data = payload.get("data") if isinstance(payload.get("data"), dict) else {}
        raw_list = data.get("list") if isinstance(data.get("list"), list) else []
        items: list[dict[str, str]] = []
        for entry in raw_list:
            if not isinstance(entry, dict):
                continue
            hist = entry.get("history") if isinstance(entry.get("history"), dict) else {}
            bvid = str(hist.get("bvid") or "").strip()
            oid = str(hist.get("oid") or "").strip()
            cid = str(hist.get("cid") or "").strip()
            if not bvid:
                continue
            cover = str(entry.get("cover") or "").strip()
            if cover.startswith("//"):
                cover = "https:" + cover
            items.append(
                {
                    "id": bvid,
                    "xsecToken": f"{oid}:{cid}" if (oid and cid) else "",
                    "title": str(entry.get("title") or "").strip(),
                    "author": str(entry.get("author_name") or "").strip(),
                    "authorId": str(entry.get("author_mid") or "").strip(),
                    "cover": cover,
                    "likes": _format_time(entry.get("view_at")),
                }
            )
        cur = data.get("cursor") if isinstance(data.get("cursor"), dict) else {}
        next_max = int(cur.get("max") or 0)
        next_view_at = int(cur.get("view_at") or 0)
        next_cursor = f"{next_max}:{next_view_at}" if (raw_list and next_max > 0 and next_view_at > 0) else ""
        return {"items": items, "cursor": next_cursor}

    def author_videos(self, author_id: str, cursor: str = "") -> dict[str, Any]:
        """拉取指定 UP 主投稿视频列表（按最新发布排序）。"""
        mid = author_id.strip()
        if not mid.isdigit():
            raise PlatformResolverError("缺少有效的 B站 UP 主 ID")
        try:
            page = max(1, int(cursor)) if cursor.strip() else 1
        except ValueError:
            page = 1
        from bilibili_resolver import BilibiliResolver  # noqa: PLC0415

        signer = BilibiliResolver(cookie=self._cookie(), timeout_seconds=self.timeout_seconds)
        signed = signer._wbi_signed_params(  # noqa: SLF001
            {"mid": mid, "ps": "20", "pn": str(page), "order": "pubdate"}
        )
        payload = self._get_json(
            "https://api.bilibili.com/x/space/wbi/arc/search",
            params=signed,
            referer=f"https://space.bilibili.com/{mid}/video",
        )
        data = payload.get("data") if isinstance(payload.get("data"), dict) else {}
        list_obj = data.get("list") if isinstance(data.get("list"), dict) else {}
        vlist = list_obj.get("vlist") if isinstance(list_obj.get("vlist"), list) else []
        items: list[dict[str, str]] = []
        for entry in vlist:
            if not isinstance(entry, dict):
                continue
            bvid = str(entry.get("bvid") or "").strip()
            if not bvid:
                continue
            cover = str(entry.get("pic") or "").strip()
            if cover.startswith("//"):
                cover = "https:" + cover
            items.append(
                {
                    "id": bvid,
                    "xsecToken": "",
                    "title": str(entry.get("title") or "").strip(),
                    "author": str(entry.get("author") or "").strip(),
                    "authorId": mid,
                    "cover": cover,
                    "likes": _format_count(entry.get("play")),
                }
            )
        page_info = data.get("page") if isinstance(data.get("page"), dict) else {}
        total_count = int(page_info.get("count") or 0)
        has_more = bool(vlist) and (page * 20 < total_count)
        return {"items": items, "cursor": str(page + 1) if has_more else ""}
