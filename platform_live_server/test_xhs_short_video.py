import tempfile
import unittest
from pathlib import Path

from xhs_short_video import (
    INTERACT_APIS,
    XhsShortVideo,
    extract_xhs_error,
    parse_author_note_item,
    parse_comment,
    parse_feed_item,
    parse_interact,
    pick_video_stream,
)


class XhsParsingTest(unittest.TestCase):
    def test_feed_item_keeps_only_video_notes(self):
        video = {
            "id": "n1", "xsec_token": "tok", "model_type": "note",
            "note_card": {"type": "video", "display_title": "标题", "user": {"nickname": "作者", "user_id": "u1"},
                          "cover": {"url_default": "http://c/1.jpg"}, "interact_info": {"liked_count": "12"}},
        }
        image = {"id": "n2", "note_card": {"type": "normal", "display_title": "图文"}}
        self.assertEqual(parse_feed_item(video), {
            "id": "n1", "xsecToken": "tok", "title": "标题", "author": "作者", "authorId": "u1", "cover": "http://c/1.jpg", "likes": "12", "duration": "", "publishTime": "",
        })
        self.assertIsNone(parse_feed_item(image))
        self.assertIsNone(parse_feed_item({"model_type": "ads"}))

    def test_author_note_item_keeps_only_playable_videos(self):
        video_note = {
            "note_id": "6b27b194000000000a03deab",
            "xsec_token": "xt",
            "type": "video",
            "display_title": "作品1",
            "user": {"nickname": "博主", "user_id": "u9"},
            "cover": {"url_default": "http://c/a.jpg"},
            "interact_info": {"liked_count": "99"},
        }
        parsed = parse_author_note_item(video_note)
        self.assertEqual(parsed, {
            "id": "6b27b194000000000a03deab",
            "xsecToken": "xt",
            "title": "作品1",
            "author": "博主",
            "authorId": "u9",
            "cover": "http://c/a.jpg",
            "likes": "99",
            "duration": "",
            "publishTime": parsed["publishTime"],
        })
        self.assertTrue(parsed["publishTime"].endswith("12-20"))
        self.assertIsNone(parse_author_note_item({**video_note, "type": "normal"}))
        self.assertIsNone(parse_author_note_item({**video_note, "note_id": "6b32085e00000002120314ca"}))

    def test_feed_item_filters_web_restricted_note_ids(self):
        restricted = {
            "id": "6b32085e00000002120314ca",
            "xsec_token": "tok",
            "note_card": {"type": "video", "display_title": "受限"},
        }
        normal = {
            "id": "6b27b194000000000a03deab",
            "xsec_token": "tok",
            "note_card": {"type": "video", "display_title": "正常"},
        }
        self.assertIsNone(parse_feed_item(restricted))
        self.assertIsNotNone(parse_feed_item(normal))

    def test_extract_xhs_error_prefers_response_msg_and_code(self):
        self.assertEqual(
            extract_xhs_error("'success'", {"msg": "账号异常，请稍后重试", "code": 300011}),
            "账号异常，请稍后重试 (300011)",
        )
        self.assertEqual(extract_xhs_error("network timeout", None), "network timeout")

    def test_prefers_h264_then_largest(self):
        video = {"capa": {"duration": 30}, "media": {"stream": {
            "h265": [{"master_url": "http://v/265.mp4", "width": 1080, "height": 1920}],
            "h264": [{"master_url": "http://v/264-small.mp4", "width": 720, "height": 1280},
                     {"master_url": "http://v/264-big.mp4", "width": 1080, "height": 1920, "backup_urls": ["http://b/1"]}],
        }}}
        play = pick_video_stream(video)
        self.assertEqual(play["url"], "http://v/264-big.mp4")
        self.assertEqual(play["codec"], "h264")
        self.assertEqual(play["backupUrls"], ["http://b/1"])
        self.assertEqual(play["duration"], 30)
        self.assertIsNone(pick_video_stream({}))

    def test_interact_info_and_apis(self):
        self.assertEqual(
            parse_interact({"liked": True, "collected": False, "liked_count": "1.2万", "collected_count": 30}),
            {"liked": True, "collected": False, "likedCount": "1.2万", "collectedCount": "30"},
        )
        self.assertEqual(INTERACT_APIS["like"]("n1"), ("/api/sns/web/v1/note/like", {"note_oid": "n1"}))
        self.assertEqual(INTERACT_APIS["uncollect"]("n1"), ("/api/sns/web/v1/note/uncollect", {"note_ids": "n1"}))

    def test_comment(self):
        comment = parse_comment({
            "id": "c1", "content": "好看", "like_count": "12", "create_time": 1795000000000, "ip_location": "浙江",
            "sub_comment_count": "2", "user_info": {"nickname": "甲"},
            "sub_comments": [{"content": "同意", "user_info": {"nickname": "乙"}}],
        })
        self.assertEqual(comment["user"], "甲")
        self.assertEqual(comment["likes"], "12")
        self.assertEqual(comment["location"], "浙江")
        self.assertEqual(comment["replies"], [{"user": "乙", "content": "同意"}])
        self.assertTrue(comment["time"])

    def test_not_installed_status(self):
        with tempfile.TemporaryDirectory() as directory:
            xhs = XhsShortVideo(Path(directory) / "c.txt", spider_path=Path(directory) / "missing")
            xhs.spider_path = Path(directory) / "missing"
            self.assertEqual(xhs.status(), {"loggedIn": False, "name": "", "installed": False})


if __name__ == "__main__":
    unittest.main()
