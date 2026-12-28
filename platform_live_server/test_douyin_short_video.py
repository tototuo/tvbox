import unittest

from douyin_short_video import DEFAULT_TTWID, DouyinShortVideo


class DouyinShortVideoTest(unittest.TestCase):
    def test_cookie_falls_back_to_default_ttwid_on_logout_and_clears_cache(self):
        provider = DouyinShortVideo(cookie="sessionid=abc")
        self.assertEqual(provider.cookie, "sessionid=abc")
        provider._cache_put("123", {"url": "https://example.com/v.mp4"})
        self.assertIsNotNone(provider._cache_get("123"))

        provider.cookie = ""
        self.assertEqual(provider.cookie, f"ttwid={DEFAULT_TTWID}")
        self.assertIsNone(provider._cache_get("123"))

    def test_parse_aweme_reads_user_digged_and_collect_stat(self):
        provider = DouyinShortVideo()
        entry = {
            "aweme_id": "7600001",
            "desc": "测试视频",
            "user_digged": 1,
            "collect_stat": 1,
            "author": {"nickname": "测试作者"},
            "statistics": {"digg_count": 12345, "collect_count": 88},
            "video": {
                "width": 720,
                "height": 1280,
                "duration": 15000,
                "play_addr": {"url_list": ["https://www.douyin.com/aweme/v1/play/?video_id=1"]},
                "cover": {"url_list": ["https://example.com/cover.jpg"]},
            },
        }
        parsed = provider._parse_aweme(entry)
        self.assertIsNotNone(parsed)
        _, play = parsed
        self.assertTrue(play["liked"])
        self.assertTrue(play["collected"])
        self.assertEqual(play["likedCount"], "1.2万")
        self.assertEqual(play["collectedCount"], "88")


if __name__ == "__main__":
    unittest.main()
