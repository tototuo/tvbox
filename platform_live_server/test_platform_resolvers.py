import json
import unittest

from douyin_resolver import DouyinResolver
from platform_common import LiveStreamCandidate, ResolvedLiveStream
from server import LiveService, StreamCache


class DouyinResolverTest(unittest.TestCase):
    @staticmethod
    def _room_with_tiers(tiers):
        qualities = [{"name": name, "level": level, "sdk_key": key} for name, level, key, _, _, _ in tiers]
        data = {
            key: {"main": {"flv": url, "sdk_params": json.dumps({"resolution": res, "vbitrate": rate})}}
            for _, _, key, url, res, rate in tiers
        }
        return {"stream_url": {"live_core_sdk_data": {"pull_data": {
            "options": {"qualities": qualities}, "stream_data": json.dumps({"data": data}),
        }}}}

    def test_picks_real_best_tier_not_downgraded_origin(self):
        room = self._room_with_tiers([
            ("原画", 5, "origin", "http://a/s_hd.flv", "1280x720", 6000000),  # 未登录被降成超清
            ("蓝光", 4, "uhd", "http://a/s_uhd.flv", "1920x1080", 8000000),
            ("超清", 3, "hd", "http://a/s_hd.flv", "1280x720", 6000000),
        ])
        candidates, name = DouyinResolver()._extract_play_candidates(room)
        self.assertEqual(name, "蓝光")
        self.assertEqual(candidates[0].url, "http://a/s_uhd.flv")

    def test_same_stream_uses_lower_tier_name(self):
        room = self._room_with_tiers([
            ("蓝光", 4, "origin", "http://a/s_hd.flv", "720x1280", 4000000),
            ("超清", 3, "hd", "http://a/s_hd.flv", "720x1280", 4000000),
            ("标清", 1, "ld", "http://a/s_ld.flv", "540x960", 1000000),
        ])
        _, name = DouyinResolver()._extract_play_candidates(room)
        self.assertEqual(name, "超清")

    def test_missing_metadata_uses_declared_tier_order(self):
        room = self._room_with_tiers([
            ("原画", 5, "origin", "https://a.example/original.flv", None, None),
            ("标清", 1, "ld", "https://a.example/lower.flv", "540x960", 1000000),
        ])
        candidates, name = DouyinResolver()._extract_play_candidates(room)
        self.assertEqual(name, "原画")
        self.assertEqual(candidates[0].url, "https://a.example/original.flv")
    def test_escaped_category_data(self):
        html = r'''<html>\"categoryData\":[{\"partition\":{\"id_str\":\"1\",\"type\":\"1\",\"title\":\"游戏\"},\"sub_partition\":[{\"partition\":{\"id_str\":\"2\",\"type\":\"1\",\"title\":\"网游\"}}]}]</html>'''
        resolver = DouyinResolver()
        parents, categories = resolver._extract_category_render_data(html)["categoryData"], None
        self.assertEqual(parents[0]["partition"]["title"], "游戏")

    def test_quality_selection_keeps_flv_and_hls(self):
        resolver = DouyinResolver()
        room = {
            "status": 2,
            "stream_url": {
                "live_core_sdk_data": {
                    "pull_data": {
                        "options": {"qualities": [
                            {"level": 1, "name": "高清", "sdk_key": "low"},
                            {"level": 4, "name": "原画", "sdk_key": "high"},
                        ]},
                        "stream_data": json.dumps({"data": {
                            "low": {"main": {"flv": "https://low.flv", "hls": "https://low.m3u8"}},
                            "high": {"main": {"flv": "https://high.flv", "hls": "https://high.m3u8"}},
                        }}),
                    },
                },
            },
        }
        candidates, quality = resolver._extract_play_candidates(room)
        self.assertEqual(quality, "原画")
        self.assertEqual([item.url for item in candidates], ["https://high.flv", "https://high.m3u8"])

    def test_python_sign_helper_returns_a_bogus(self):
        from douyin_sign import get_a_bogus

        resolver = DouyinResolver(timeout_seconds=3)
        signed = resolver._signed_url("https://live.douyin.com/test", {"aid": 6383})
        self.assertIn("a_bogus=", signed)

        rands = iter([0.1234, 0.5678, 0.9012])
        times = iter([1715000000123, 1715000000456])
        params = (
            "aid=6383&app_name=douyin_web&live_id=1&device_platform=web&language=zh-CN"
            "&enter_from=web_live&cookie_enabled=true&screen_width=1920&screen_height=1080"
            "&browser_language=zh-CN&browser_platform=MacIntel&browser_name=Chrome"
            "&browser_version=124.0.0.0&web_rid=123456789"
        )
        ua = (
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            "(KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36"
        )
        sig = get_a_bogus(params, ua, rand_fn=lambda: next(rands), now_ms=lambda: next(times))
        self.assertEqual(
            sig,
            "E7mhBdugDifihdWk5WoLfY3q64P3Ygcg0trEMD2fTnVWng39HMTa9exo9OJvD6ujLG/"
            "lIeYjy4hbT3ohrQ2y8qwf9W0L/25gsDSkKl12so0j53inCLf/E0iE5hsAtFH8svr4iKi8ow"
            "ICSYyhldAJ5kIlO62-zo0/93R=",
        )


class LiveServiceTest(unittest.TestCase):
    def test_sites_expose_server_platforms(self):
        service = LiveService(cache_seconds=30, request_timeout_seconds=2)
        self.assertEqual([site.id for site in service.sites()], ["douyin", "xhs"])

    def test_cache_isolated_by_site_and_room(self):
        cache = StreamCache(cache_seconds=60)
        calls = []

        def resolve(room_id):
            calls.append(room_id)
            return ResolvedLiveStream(
                room_id=room_id,
                title="title",
                anchor="anchor",
                quality="原画",
                candidates=(LiveStreamCandidate("cdn", f"https://{room_id}.test/live.flv", "flv"),),
                headers={},
            )

        cache.get_or_resolve("douyin", "123", resolve)
        cache.get_or_resolve("xhs", "123", resolve)
        cache.get_or_resolve("douyin", "123", resolve)
        self.assertEqual(calls, ["123", "123"])


if __name__ == "__main__":
    unittest.main()
