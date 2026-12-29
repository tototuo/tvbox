"""短视频平台解析基类：统一推荐流、播放、评论、互动与历史记录上报接口，各平台按需重写。"""

from __future__ import annotations

from abc import ABC, abstractmethod
from typing import Any, Callable

from platform_common import PlatformResolverError

SingleQueryFn = Callable[[dict[str, list[str]], str], str]


class ShortVideoProvider(ABC):
    """短视频平台抽象基类。新增平台只需继承并实现核心方法，在 server.py 注册即可。"""

    @abstractmethod
    def feed(self, cursor: str = "") -> dict[str, Any]:
        raise NotImplementedError

    @abstractmethod
    def video(self, item_id: str, token: str = "") -> dict[str, Any]:
        raise NotImplementedError

    @abstractmethod
    def comments(self, item_id: str, token: str = "", cursor: str = "") -> dict[str, Any]:
        raise NotImplementedError

    def interact(self, item_id: str, action: str, token: str = "") -> dict[str, Any]:
        raise PlatformResolverError("当前平台暂不支持点赞/收藏操作")

    def report_history(self, item_id: str, token: str = "", progress: int = 0) -> dict[str, Any]:
        return {"reported": False}

    def danmaku(self, item_id: str, token: str = "") -> dict[str, Any]:
        return {"items": []}

    def history_list(self, cursor: str = "") -> dict[str, Any]:
        return {"items": [], "cursor": ""}

    def author_videos(self, author_id: str, cursor: str = "") -> dict[str, Any]:
        raise PlatformResolverError("当前平台暂不支持查看作者主页视频")

    def search(self, keyword: str, cursor: str = "") -> dict[str, Any]:
        raise PlatformResolverError("当前平台暂不支持搜索视频")

    def dispatch(
        self,
        action: str,
        query: dict[str, list[str]],
        single_query: SingleQueryFn,
    ) -> dict[str, Any]:
        """将 /v1/<platform>/<action> 分发到对应方法；子类可重写以扩展专属路由（如扫码登录）。"""
        if action == "feed":
            return self.feed(query.get("cursor", [""])[0])
        if action == "video":
            return self.video(single_query(query, "id"), query.get("token", [""])[0])
        if action == "comments":
            return self.comments(
                single_query(query, "id"),
                query.get("token", [""])[0],
                query.get("cursor", [""])[0],
            )
        if action == "interact":
            return self.interact(
                single_query(query, "id"),
                single_query(query, "action"),
                query.get("token", [""])[0],
            )
        if action == "history":
            try:
                progress = int(query.get("progress", ["0"])[0] or 0)
            except ValueError:
                progress = 0
            return self.report_history(
                single_query(query, "id"),
                query.get("token", [""])[0],
                progress,
            )
        if action == "danmaku":
            return self.danmaku(single_query(query, "id"), query.get("token", [""])[0])
        if action == "history/list":
            return self.history_list(query.get("cursor", [""])[0])
        if action == "author/videos":
            return self.author_videos(
                single_query(query, "authorId"),
                query.get("cursor", [""])[0],
            )
        if action == "search":
            return self.search(
                single_query(query, "keyword"),
                query.get("cursor", [""])[0],
            )
        raise PlatformResolverError("接口不存在")
