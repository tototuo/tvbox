import tempfile
import unittest
from pathlib import Path

from xhs_short_video import XhsShortVideo, parse_feed_item, pick_video_stream


class XhsParsingTest(unittest.TestCase):
    def test_feed_item_keeps_only_video_notes(self):
        video = {
            "id": "n1", "xsec_token": "tok", "model_type": "note",
            "note_card": {"type": "video", "display_title": "标题", "user": {"nickname": "作者"},
                          "cover": {"url_default": "http://c/1.jpg"}, "interact_info": {"liked_count": "12"}},
        }
        image = {"id": "n2", "note_card": {"type": "normal", "display_title": "图文"}}
        self.assertEqual(parse_feed_item(video), {
            "id": "n1", "xsecToken": "tok", "title": "标题", "author": "作者", "cover": "http://c/1.jpg", "likes": "12",
        })
        self.assertIsNone(parse_feed_item(image))
        self.assertIsNone(parse_feed_item({"model_type": "ads"}))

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

    def test_not_installed_status(self):
        with tempfile.TemporaryDirectory() as directory:
            xhs = XhsShortVideo(Path(directory) / "c.txt", spider_path=Path(directory) / "missing")
            xhs.spider_path = Path(directory) / "missing"
            self.assertEqual(xhs.status(), {"loggedIn": False, "name": "", "installed": False})


if __name__ == "__main__":
    unittest.main()
