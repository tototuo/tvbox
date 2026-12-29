"""小红书短视频：扫码登录 + 首页推荐流里的视频笔记 + 视频播放地址。

签名和登录协议依赖第三方项目 Spider_XHS（https://github.com/cv-cat/Spider_XHS，无开源许可证，
**不随本仓库分发**）。需要自行把它放到服务器上（默认 ~/Software/spider_xhs，可用环境变量
TVBOX_SPIDER_XHS_PATH 指定），并安装其 Python / npm 依赖；没有它时本模块的接口返回“未安装”。

登录 Cookie 只保存在服务端本机文件（权限 600），不返回给电视。
所有请求串行执行（Spider_XHS 的会话不是线程安全的），频率和真人刷视频差不多。
"""
from __future__ import annotations

import json
import os
import sys
import threading
import time
import urllib.parse
from pathlib import Path

from platform_common import PlatformResolverError, rank_vod_urls_by_speed
from short_video_base import ShortVideoProvider, SingleQueryFn

DEFAULT_SPIDER_PATH = Path.home() / "Software" / "spider_xhs"
HOMEFEED_CATEGORY = "homefeed_recommend"
QR_SESSION_TTL_SECONDS = 300
PLAY_HEADERS = {
    "Referer": "https://www.xiaohongshu.com/",
    "User-Agent": (
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
    ),
}


class XhsShortVideo(ShortVideoProvider):
    def __init__(self, cookie_path: Path, spider_path: Path | None = None):
        self.cookie_path = cookie_path
        self.spider_path = Path(os.environ.get("TVBOX_SPIDER_XHS_PATH") or spider_path or DEFAULT_SPIDER_PATH).expanduser()
        self._lock = threading.RLock()
        self._apis = None  # 登录后的 XHS_Apis，懒加载
        self._user_name = ""
        self._logins: dict[str, tuple[object, dict, dict, float]] = {}  # qr_id -> (login api, cookies, qr, 创建时间)

    # ---------- Spider_XHS 加载 ----------

    @property
    def installed(self) -> bool:
        return (self.spider_path / "apis" / "xhs_pc_apis.py").exists()

    def _modules(self):
        if not self.installed:
            raise PlatformResolverError(f"服务端没有安装 Spider_XHS（{self.spider_path}），小红书不可用")
        if str(self.spider_path) not in sys.path:
            sys.path.insert(0, str(self.spider_path))
        from apis.xhs_pc_apis import XHS_Apis  # noqa: PLC0415 - 第三方代码按需加载
        from apis.xhs_pc_login_apis import XHSLoginApi  # noqa: PLC0415
        from xhs_utils.xhs_pc.auth import XHSPcAuth  # noqa: PLC0415
        return XHS_Apis, XHSLoginApi, XHSPcAuth

    def saved_cookie(self) -> str:
        try:
            return self.cookie_path.read_text(encoding="utf-8").strip()
        except OSError:
            return ""

    def _ensure_apis(self):
        """用保存的 Cookie 恢复登录；失效（user/me 失败）时抛错。"""
        if self._apis is not None:
            return self._apis
        cookie = self.saved_cookie()
        if not cookie:
            raise PlatformResolverError("小红书未登录，请先扫码登录")
        xhs_apis, _, xhs_auth = self._modules()
        try:
            auth = xhs_auth.from_cookie(cookie)  # 内部会调 user/me
        except Exception as error:  # noqa: BLE001
            raise PlatformResolverError(f"小红书登录已失效，请重新扫码（{str(error)[:60]}）") from error
        apis = xhs_apis(auth)
        ok, _, res = apis.get_user_me()
        if ok:
            self._user_name = str(((res or {}).get("data") or {}).get("nickname") or "")
        self._apis = apis
        return apis

    # ---------- 登录 ----------

    def status(self) -> dict[str, object]:
        with self._lock:
            if not self.installed:
                return {"loggedIn": False, "name": "", "installed": False}
            if not self.saved_cookie():
                return {"loggedIn": False, "name": "", "installed": True}
            try:
                self._ensure_apis()
            except PlatformResolverError as error:
                return {"loggedIn": False, "name": "", "installed": True, "expired": True, "message": str(error)}
            return {"loggedIn": True, "name": self._user_name, "installed": True}

    def generate(self) -> dict[str, str]:
        with self._lock:
            _, xhs_login, _ = self._modules()
            login = xhs_login()
            cookies = login.generate_init_cookies()
            ok, msg, qr = login.generate_qrcode(cookies)
            if not ok:
                raise PlatformResolverError(f"小红书获取二维码失败：{msg}")
            cookies = qr["cookies"]
            # 和浏览器一样：先匿名轮询一次，再上报设备指纹，之后才能扫码
            ok, msg, cookies = login.check_qrcode_status(qr["qr_id"], qr["code"], cookies)
            if ok or msg != "请扫描二维码":
                raise PlatformResolverError(f"小红书二维码状态异常：{msg}")
            login.ensure_webprofile(cookies)
            now = time.time()
            self._logins = {k: v for k, v in self._logins.items() if now - v[3] < QR_SESSION_TTL_SECONDS}
            self._logins[str(qr["qr_id"])] = (login, cookies, qr, now)
            return {"url": qr["qr_url"], "qrcodeKey": str(qr["qr_id"])}

    def poll(self, qrcode_key: str) -> dict[str, object]:
        with self._lock:
            session = self._logins.get(qrcode_key)
            if session is None:
                return {"state": "expired", "message": "二维码已过期，请重新获取"}
            login, cookies, qr, created = session
            ok, msg, cookies = login.check_qrcode_status(qr["qr_id"], qr["code"], cookies)
            self._logins[qrcode_key] = (login, cookies, qr, created)
            if not ok:
                if msg == "二维码已过期":
                    self._logins.pop(qrcode_key, None)
                    return {"state": "expired", "message": "二维码已过期，请重新获取"}
                if msg == "请扫描二维码":
                    return {"state": "waiting", "message": "请用小红书 App 扫码"}
                return {"state": "scanned", "message": msg or "已扫码，请在手机上确认"}
            ok, user, cookies = login.get_user_info(cookies)
            if not ok or user.get("guest") is not False:
                return {"state": "error", "message": "登录确认失败（仍是访客身份），请重试"}
            self._save(login.cookies_to_str(cookies))
            self._logins.pop(qrcode_key, None)
            self._user_name = str(user.get("nickname") or "")
            return {"state": "success", "message": f"已登录：{self._user_name or '小红书账号'}"}

    def logout(self) -> None:
        with self._lock:
            try:
                self.cookie_path.unlink()
            except FileNotFoundError:
                pass
            self._apis = None
            self._user_name = ""

    def _save(self, cookie: str) -> None:
        temp = self.cookie_path.with_suffix(".tmp")
        fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(cookie + "\n")
        os.replace(temp, self.cookie_path)
        self._apis = None  # 下次用新 Cookie 重建

    # ---------- 推荐流 / 播放 ----------

    def feed(self, cursor: str = "") -> dict[str, object]:
        """首页推荐里的视频笔记。cursor 是上一页返回的不透明字符串，空表示第一页。"""
        with self._lock:
            apis = self._ensure_apis()
            state = json.loads(cursor) if cursor else {"score": "", "index": 0, "refresh": 1}
            items: list[dict] = []
            for _ in range(3):  # 一页里视频太少就多拉几页
                ok, msg, res = apis.get_homefeed_recommend(
                    HOMEFEED_CATEGORY, state["score"], state["refresh"], state["index"],
                )
                if not ok:
                    err = extract_xhs_error(msg, res)
                    self._apis = None if "登录" in err else self._apis
                    raise PlatformResolverError(f"小红书推荐流获取失败：{err}")
                data = (res or {}).get("data") or {}
                raw = data.get("items") or []
                items.extend(video for video in (parse_feed_item(item) for item in raw) if video)
                state = {"score": data.get("cursor_score", ""), "index": state["index"] + len(raw), "refresh": 3}
                if len(items) >= 6 or not raw:
                    break
            return {"items": items, "cursor": json.dumps(state)}

    def search(self, keyword: str, cursor: str = "") -> dict[str, object]:
        """按关键词搜索小红书视频笔记（note_type=1 仅视频）。"""
        clean = keyword.strip()
        if not clean:
            return {"items": [], "cursor": ""}
        try:
            page = max(1, int(cursor.strip() or "1"))
        except ValueError:
            page = 1
        with self._lock:
            apis = self._ensure_apis()
            ok, msg, res = apis.search_note(query=clean, page=page, note_type=1)
            if not ok:
                err = extract_xhs_error(msg, res)
                self._apis = None if "登录" in err else self._apis
                raise PlatformResolverError(f"小红书搜索失败：{err}")
            data = (res or {}).get("data") or {}
            raw = data.get("items") or []
            items = [video for video in (parse_feed_item(item) for item in raw) if video]
            has_more = bool(data.get("has_more"))
            return {"items": items, "cursor": str(page + 1) if has_more and items else ""}

    def author_videos(self, author_id: str, cursor: str = "") -> dict[str, object]:
        """拉取指定小红书博主的视频笔记列表。"""
        uid = author_id.strip()
        if not uid:
            raise PlatformResolverError("缺少小红书作者 ID")
        with self._lock:
            apis = self._ensure_apis()
            next_cursor = cursor.strip()
            items: list[dict] = []
            for _ in range(3):
                ok, msg, res = apis.get_user_note_info(uid, next_cursor)
                if not ok:
                    raise PlatformResolverError(f"小红书作者视频获取失败：{extract_xhs_error(msg, res)}")
                data = (res or {}).get("data") or {}
                notes = data.get("notes") or []
                for note in notes:
                    parsed = parse_author_note_item(note, uid)
                    if parsed:
                        items.append(parsed)
                has_more = bool(data.get("has_more"))
                next_cursor = str(data.get("cursor") or "") if has_more else ""
                if len(items) >= 8 or not has_more or not next_cursor:
                    break
            return {"items": items, "cursor": next_cursor}

    def video(self, note_id: str, xsec_token: str) -> dict[str, object]:
        with self._lock:
            apis = self._ensure_apis()
            encoded_token = urllib.parse.quote(xsec_token, safe="")
            url = f"https://www.xiaohongshu.com/explore/{note_id}?xsec_token={encoded_token}&xsec_source=pc_feed"
            ok, msg, res = apis.get_note_info(url)
            if not ok:
                raise PlatformResolverError(f"小红书视频获取失败：{extract_xhs_error(msg, res)}")
            items = ((res or {}).get("data") or {}).get("items") or []
            note = (items[0].get("note_card") if items else None) or {}
            play = pick_video_stream(note.get("video") or {})
            if not play:
                raise PlatformResolverError("这条笔记没有可播放的视频")
            ranked_urls = rank_vod_urls_by_speed(
                [str(play.get("url") or ""), *(play.get("backupUrls") or [])],
                headers=PLAY_HEADERS,
            )
            if ranked_urls:
                play = {**play, "url": ranked_urls[0], "backupUrls": ranked_urls[1:]}
            return {**play, **parse_interact(note.get("interact_info") or {}), "headers": PLAY_HEADERS}

    def comments(self, note_id: str, xsec_token: str, cursor: str = "") -> dict[str, object]:
        """一级评论（每页约 10 条），附带前几条楼中楼回复。"""
        with self._lock:
            apis = self._ensure_apis()
            ok, msg, res = apis.get_note_out_comment(note_id, cursor, xsec_token)
            if not ok:
                raise PlatformResolverError(f"小红书评论获取失败：{extract_xhs_error(msg, res)}")
            data = (res or {}).get("data") or {}
            return {
                "comments": [parse_comment(item) for item in data.get("comments") or [] if isinstance(item, dict)],
                "cursor": str(data.get("cursor") or ""),
                "hasMore": bool(data.get("has_more")),
            }

    def interact(self, note_id: str, action: str, token: str = "") -> dict[str, object]:
        """点赞 / 取消点赞 / 收藏 / 取消收藏。Spider_XHS 没有这几个写接口，用它的通用签名自己发。"""
        api, data = INTERACT_APIS[action](note_id) if action in INTERACT_APIS else (None, None)
        if api is None:
            raise PlatformResolverError(f"不支持的操作：{action}")
        with self._lock:
            apis = self._ensure_apis()
            headers, cookies, body = apis._request_params(api, data, "POST")  # noqa: SLF001 - 复用第三方签名
            response = apis.http.post(apis.base_url + api, headers=headers, data=body, cookies=cookies, timeout=15)
            try:
                result = response.json()
            except ValueError as error:
                raise PlatformResolverError(f"小红书返回异常：HTTP {response.status_code}") from error
            if not result.get("success"):
                raise PlatformResolverError(f"小红书操作失败：{result.get('msg') or result.get('code')}")
            return {"ok": True, "action": action}

    def dispatch(
        self,
        action: str,
        query: dict[str, list[str]],
        single_query: SingleQueryFn,
    ) -> dict[str, object]:
        if action == "login/status":
            return self.status()
        if action == "login/qrcode":
            return self.generate()
        if action == "login/poll":
            return self.poll(single_query(query, "key"))
        if action == "login/logout":
            self.logout()
            return {"loggedIn": False}
        return super().dispatch(action, query, single_query)


INTERACT_APIS = {
    "like": lambda note_id: ("/api/sns/web/v1/note/like", {"note_oid": note_id}),
    "unlike": lambda note_id: ("/api/sns/web/v1/note/dislike", {"note_oid": note_id}),
    "collect": lambda note_id: ("/api/sns/web/v1/note/collect", {"note_id": note_id}),
    "uncollect": lambda note_id: ("/api/sns/web/v1/note/uncollect", {"note_ids": note_id}),
}


def parse_interact(info: dict) -> dict[str, object]:
    """笔记详情里的互动信息：自己是否已点赞 / 收藏，以及点赞数、收藏数（字符串，可能是“1.2万”）。"""
    return {
        "liked": bool(info.get("liked")),
        "collected": bool(info.get("collected")),
        "likedCount": str(info.get("liked_count") or "0"),
        "collectedCount": str(info.get("collected_count") or "0"),
    }


def parse_comment(item: dict) -> dict[str, object]:
    user = item.get("user_info") or {}
    created = item.get("create_time") or 0
    return {
        "id": str(item.get("id") or ""),
        "user": str(user.get("nickname") or ""),
        "content": str(item.get("content") or ""),
        "likes": str(item.get("like_count") or "0"),
        "time": time.strftime("%m-%d", time.localtime(int(created) / 1000)) if created else "",
        "location": str(item.get("ip_location") or ""),
        "replyCount": str(item.get("sub_comment_count") or "0"),
        "replies": [
            {"user": str((sub.get("user_info") or {}).get("nickname") or ""), "content": str(sub.get("content") or "")}
            for sub in (item.get("sub_comments") or [])[:3]
            if isinstance(sub, dict)
        ],
    }


def extract_xhs_error(msg: object, res: object) -> str:
    """优先从原始响应 JSON 里提取真实错误（Spider_XHS 在缺少 success 字段时会把 KeyError("'success'") 当成 msg）。"""
    if isinstance(res, dict):
        real_msg = str(res.get("msg") or "").strip()
        code = res.get("code")
        if real_msg and code is not None:
            return f"{real_msg} ({code})"
        if real_msg:
            return real_msg
        if code is not None:
            return f"code={code}"
    return str(msg or "未知错误")


def is_web_restricted_note_id(note_id: str) -> bool:
    """24 位 note_id 中第 8..16 位为 00000002 的笔记在小红书 Web 端稳定返回 300011，无法拉取视频流。"""
    return len(note_id) == 24 and note_id[8:16] == "00000002"


def _format_duration_sec(raw: object) -> str:
    try:
        sec = int(float(raw or 0))
    except (TypeError, ValueError):
        return ""
    if sec <= 0:
        return ""
    if sec >= 3600:
        return f"{sec // 3600}:{(sec % 3600) // 60:02d}:{sec % 60:02d}"
    return f"{sec // 60:02d}:{sec % 60:02d}"


def _format_publish_time(note_id: str, card: dict) -> str:
    for tag in (card.get("corner_tag_info") or []):
        if isinstance(tag, dict) and tag.get("type") == "publish_time" and tag.get("text"):
            return str(tag.get("text")).strip()
    if len(note_id) == 24:
        try:
            ts = int(note_id[:8], 16)
            if 1356998400 <= ts <= 4102444800:  # 2013-01-01 .. 2100-01-01
                now_tm = time.localtime()
                item_tm = time.localtime(ts)
                return time.strftime("%m-%d" if now_tm.tm_year == item_tm.tm_year else "%Y-%m-%d", item_tm)
        except ValueError:
            pass
    return ""


def parse_feed_item(item: dict) -> dict | None:
    """首页推荐的一项 → 视频笔记摘要；图文笔记或 Web 端受限笔记返回 None。"""
    card = item.get("note_card") if isinstance(item, dict) else None
    if not isinstance(card, dict) or card.get("type") != "video":
        return None
    note_id = str(item.get("id") or card.get("note_id") or "")
    if is_web_restricted_note_id(note_id):
        return None
    user = card.get("user") or {}
    cover = card.get("cover") or {}
    video_meta = card.get("video") if isinstance(card.get("video"), dict) else {}
    capa = video_meta.get("capa") if isinstance(video_meta.get("capa"), dict) else {}
    return {
        "id": note_id,
        "xsecToken": str(item.get("xsec_token") or ""),
        "title": str(card.get("display_title") or ""),
        "author": str(user.get("nickname") or user.get("nick_name") or ""),
        "authorId": str(user.get("user_id") or ""),
        "cover": str(cover.get("url_default") or cover.get("url") or ""),
        "likes": str((card.get("interact_info") or {}).get("liked_count") or ""),
        "duration": _format_duration_sec(capa.get("duration") or video_meta.get("duration")),
        "publishTime": _format_publish_time(note_id, card),
    }


def parse_author_note_item(note: dict, fallback_uid: str = "") -> dict | None:
    """博主主页的一项笔记 → 视频笔记摘要；图文笔记或 Web 端受限笔记返回 None。"""
    if not isinstance(note, dict) or note.get("type") != "video":
        return None
    note_id = str(note.get("note_id") or note.get("id") or "")
    if not note_id or is_web_restricted_note_id(note_id):
        return None
    user = note.get("user") or {}
    cover = note.get("cover") or {}
    video_meta = note.get("video") if isinstance(note.get("video"), dict) else {}
    capa = video_meta.get("capa") if isinstance(video_meta.get("capa"), dict) else {}
    return {
        "id": note_id,
        "xsecToken": str(note.get("xsec_token") or ""),
        "title": str(note.get("display_title") or ""),
        "author": str(user.get("nickname") or user.get("nick_name") or ""),
        "authorId": str(user.get("user_id") or fallback_uid or ""),
        "cover": str(cover.get("url_default") or cover.get("url") or ""),
        "likes": str((note.get("interact_info") or {}).get("liked_count") or ""),
        "duration": _format_duration_sec(capa.get("duration") or video_meta.get("duration")),
        "publishTime": _format_publish_time(note_id, note),
    }


def pick_video_stream(video: dict) -> dict | None:
    """优先 H.264（电视兼容性最好），其次 H.265；返回 url / 备用地址 / 宽高 / 时长。"""
    streams = ((video.get("media") or {}).get("stream") or {})
    duration = (video.get("capa") or {}).get("duration") or 0
    for codec in ("h264", "EF4", "h265", "EF5", *[key for key in streams if key not in ("h264", "EF4", "h265", "EF5")]):
        for stream in sorted(streams.get(codec) or [], key=lambda s: -(s.get("height") or 0) * (s.get("width") or 0)):
            url = stream.get("master_url") or stream.get("url")
            backups = [u for u in (stream.get("backup_urls") or []) if u]
            if url or backups:
                return {
                    "url": url or backups[0],
                    "backupUrls": backups,
                    "codec": codec,
                    "width": stream.get("width") or 0,
                    "height": stream.get("height") or 0,
                    "duration": duration,
                }
    return None
