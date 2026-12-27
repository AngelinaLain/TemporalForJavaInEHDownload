import json
import unittest
from types import SimpleNamespace as Obj
from unittest.mock import Mock, patch
from temporalio.api.common.v1 import Payload

import worker
from payload_codec import PixivPayloadCodec


class FakeApi:
    instances = []

    def __init__(self, **kwargs):
        self.kwargs = kwargs
        self.access_token = None
        self.auth_count = 0
        FakeApi.instances.append(self)

    def auth(self, refresh_token):
        self.auth_count += 1
        self.access_token = "access"
        return Obj(response=Obj(user=Obj(id=7, name="author")))

    def search_novel(self, *args, **kwargs):
        novel = Obj(id=123, title="A", user=Obj(id=7, name="author"),
                    series=Obj(id=55), image_urls=Obj(large="https://i.pximg.net/a.jpg"),
                    tags=[Obj(name="tag")], caption="summary")
        return Obj(novels=[novel], next_url="https://example.test/?offset=30")

    def novel_detail(self, novel_id):
        novel = Obj(id=novel_id, title="Chapter A", user=Obj(id=7, name="author"),
                    series=Obj(id=55), image_urls=Obj(large="https://i.pximg.net/a.jpg"),
                    tags=[Obj(name="tag")], caption="summary")
        return Obj(novel=novel)

    def user_novels(self, user_id, **kwargs):
        return self.search_novel()

    def search_user(self, word, **kwargs):
        return Obj(user_previews=[Obj(user=Obj(id=7, name="author"))])

    def webview_novel(self, novel_id):
        return Obj(text="A real body", series_navigation=Obj(content_order=3), cover_url=None)

    def illust_detail(self, illust_id):
        return Obj(illust=Obj(meta_pages=[Obj(image_urls=Obj(original="https://i.pximg.net/page0.jpg")),
                                          Obj(image_urls=Obj(original="https://i.pximg.net/page1.jpg"))]))


class WorkerTest(unittest.TestCase):
    def test_series_page_length_is_not_a_verified_total(self):
        page = Obj(novel_series_detail=Obj(title="S"), novels=[Obj(id=42, title="chapter")])
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)), \
                patch.object(worker, "call", return_value=page):
            request = {"series_id": 99, "refresh_token": "one"}
            self.assertEqual(0, worker.fetch_pixiv_series(request)["total_novels"])
            page.novel_series_detail.content_count = 2
            self.assertEqual(2, worker.fetch_pixiv_series(request)["total_novels"])
            request["index_only"] = True
            self.assertEqual([{"novel_id": 42, "series_order": 1}], worker.fetch_pixiv_series(request)["chapters"])

    def test_stage_returns_only_id_and_binds_ciphertext_to_run_and_novel(self):
        store = Mock()
        store.get.return_value = None
        cipher = worker.AESGCM(b"A" * 32)
        run = "12345678-1234-5678-9abc-123456789012"
        request = {"parent_run_id": run, "novel_id": 123, "refresh_token": "secret"}
        novel = {"novel_id": 123, "content": "正文" * 400000}
        with patch.object(worker, "stage_redis", store), patch.object(worker, "stage_cipher", cipher), \
                patch.object(worker, "fetch_pixiv_novel", return_value=novel) as fetch:
            self.assertEqual(123, worker.stage_pixiv_chapter(request))
            key, data = store.set.call_args.args
            self.assertEqual(f"pixiv:stage:v1:{run}:123".encode(), key)
            self.assertEqual({"ex": 604800, "nx": True}, store.set.call_args.kwargs)
            self.assertEqual(novel, json.loads(cipher.decrypt(data[:12], data[12:], key)))
            store.get.return_value = data
            self.assertEqual(123, worker.stage_pixiv_chapter(request))
            fetch.assert_called_once()
            with self.assertRaises(worker.ApplicationError):
                worker.stage_pixiv_chapter(dict(request, novel_id=124))

    def test_clients_are_cached_per_token_and_proxy_is_only_on_api(self):
        FakeApi.instances.clear()
        manager = worker.PixivClientManager("http://10.10.10.32:7893", FakeApi)
        first, user_id, name = manager.get("one")
        self.assertEqual((user_id, name), ("7", "author"))
        self.assertIs(first, manager.get("one")[0])
        self.assertIsNot(first, manager.get("two")[0])
        self.assertEqual(1, first.auth_count)
        self.assertEqual((10, 45), first.kwargs["timeout"])
        self.assertEqual({"http": "http://10.10.10.32:7893", "https": "http://10.10.10.32:7893"},
                         first.kwargs["proxies"])

    def test_search_returns_snake_case_metadata_without_content(self):
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)):
            result = worker.search_pixiv_novels({"keyword": "A", "refresh_token": "one", "offset": 0})
        self.assertEqual(123, result["novels"][0]["novel_id"])
        self.assertIsNone(result["novels"][0]["content"])
        self.assertEqual(30, result["next_offset"])
        self.assertTrue(result["has_next"])

    def test_proxy_credentials_are_url_encoded(self):
        manager = worker.PixivClientManager("http://10.10.10.32:7893", FakeApi,
                                            proxy_user="user@lan", proxy_password="p:a#s")
        api, _, _ = manager.get("one")
        self.assertEqual("http://user%40lan:p%3Aa%23s@10.10.10.32:7893", api.kwargs["proxies"]["https"])

    def test_fetch_novel_unwraps_pixivpy3_detail_response(self):
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)):
            result = worker.fetch_pixiv_novel({"novel_id": 29769317, "refresh_token": "one"})
        self.assertEqual(29769317, result["novel_id"])
        self.assertEqual("Chapter A", result["title"])
        self.assertEqual("A real body", result["content"])
        self.assertEqual(3, result["series_order"])
        self.assertEqual("https://i.pximg.net/a.jpg", result["cover_url"])

    def test_embedded_image_markers_resolve_to_original_urls(self):
        body = "Before [uploadedimage:9] and [pixivimage:123-2]"
        webview = Obj(text_embedded_images={"9": {"urls": {"original": "https://i.pximg.net/upload.jpg"}}})
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)):
            api, _, _ = worker.clients.get("one")
            result = worker.embedded_images(api, "one", 42, webview, body)
        self.assertEqual({"[uploadedimage:9]": "https://i.pximg.net/upload.jpg",
                          "[pixivimage:123-2]": "https://i.pximg.net/page1.jpg"}, result)

    def test_deep_scan_reports_codepoint_offsets_and_no_prose(self):
        source = " [uploadedimage:3]甲\u3000😀[newpage][chapter:乙]\n[pixivimage:17-2][uploadedimage:3]尾"
        layout = worker.illustration_layout(source)
        self.assertEqual(worker.hashlib.sha256("甲😀\x00乙尾".encode()).hexdigest(), layout["digest"])
        self.assertEqual([0, 4, 4], [a["offset"] for a in layout["anchors"]])
        self.assertNotIn("甲", json.dumps(layout, ensure_ascii=False))
        self.assertLess(len(json.dumps(worker.illustration_layout("文" * 2000000))), 150)

    def test_deep_checkpoint_is_scoped_and_never_calls_image_api_for_a_check(self):
        job = {"batch_id": "12345678-1234-5678-9abc-123456789012", "novel_id": 42, "refresh_token": "private"}
        cache = {}
        store = Mock()
        store.get.side_effect = cache.get
        store.set.side_effect = lambda key, value, **kw: cache.setdefault(key, value)
        view = {"id": 42, "text": "demo[pixivimage:19]"}
        with patch.object(worker, "stage_redis", store), patch.object(worker, "stage_cipher", worker.AESGCM(b"D"*32)), \
                patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)), \
                patch.object(worker, "call",return_value=view) as call:
            layout = worker.compare_pixiv_illustrations(job)
            self.assertEqual(layout, worker.compare_pixiv_illustrations(job))
            call.assert_called_once()
            self.assertEqual("webview_novel", call.call_args.args[1])
            self.assertFalse(any("private" in str(key) for key in cache))
            self.assertEqual(10, store.set.call_args_list[0].kwargs["ex"])
            self.assertEqual(7200, store.set.call_args_list[1].kwargs["ex"])
            self.assertNotIn(b"pixivimage", store.set.call_args_list[1].args[1])

    def test_account_gate_waits_on_a_shared_slot(self):
        store = Mock()
        store.set.side_effect = [False, True]
        store.pttl.return_value = 1234
        with patch.object(worker, "stage_redis", store), patch.object(worker.time, "sleep") as wait:
            worker.pace_comparison("private")
        wait.assert_called_once_with(1.234)
        self.assertEqual({"ex": 10, "nx": True}, store.set.call_args.kwargs)

    def test_repair_keeps_marker_order_without_returning_body(self):
        url = "https://i.pximg.net/7.jpg"
        view = {"id": "42", "text": "正文" * 500000 + "[uploadedimage:7]" * 2,
                "images": {"7": {"urls": {"original": url}}}}
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)), \
                patch.object(worker, "call", return_value=view) as call:
            data = worker.resolve_pixiv_illustrations({"novel_id": 42, "refresh_token": "secret"})
            self.assertEqual([{"marker": "[uploadedimage:7]", "url": url}] * 2, data)
            self.assertEqual("webview_novel", call.call_args.args[1])

    def test_app_webview_images_reach_novel_without_anonymous_ajax(self):
        class IllustratedApi(FakeApi):
            def webview_novel(self, novel_id):
                return {"text": "A [uploadedimage:7] B [uploadedimage:8] [uploadedimage:7]",
                        "images": {
                            "7": {"novelImageId": "7", "urls": {"original": "https://i.pximg.net/a.jpg",
                                                              "1200x1200": "https://i.pximg.net/s.jpg"}},
                            "8": {"novelImageId": 8, "urls": {"1200x1200": "https://i.pximg.net/b.png"}},
                        }}

        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=IllustratedApi)), \
                patch.object(worker.requests, "get") as get:
            result = worker.fetch_pixiv_novel({"novel_id": 42, "refresh_token": "one"})
        self.assertEqual({"[uploadedimage:7]": "https://i.pximg.net/a.jpg",
                          "[uploadedimage:8]": "https://i.pximg.net/b.png"}, result["embedded_images"])
        get.assert_not_called()

    def test_incomplete_or_mismatched_app_image_uses_legacy_map_by_id(self):
        novel = {"images": {"7": {"novelImageId": "8", "urls": {"original": "https://i.pximg.net/wrong.jpg"}}},
                 "text_embedded_images": None,
                 "textEmbeddedImages": {"7": {"urls": {"480mw": "https://i.pximg.net/7.jpg"}}}}
        self.assertEqual("https://i.pximg.net/7.jpg", worker.novel_image_url(novel, "7"))
        self.assertIsNone(worker.novel_image_url(novel, "9"))

    def test_uploaded_image_metadata_falls_back_to_pixiv_novel_endpoint(self):
        payload = {"body": {"textEmbeddedImages": {"9": {"urls": {"original": "https://i.pximg.net/upload.jpg"}}}}}
        response = Obj(raise_for_status=lambda: None, json=lambda: payload)
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)), \
             patch.object(worker.requests, "get", return_value=response) as get:
            api, _, _ = worker.clients.get("one")
            images = worker.embedded_images(api, "one", 42, Obj(), "[uploadedimage:9]")
        self.assertEqual("https://i.pximg.net/upload.jpg", images["[uploadedimage:9]"])
        self.assertEqual("https://www.pixiv.net/ajax/novel/42", get.call_args.args[0])

    def test_embedded_image_uses_available_large_url(self):
        webview = Obj(text_embedded_images={"9": {"urls": {"large": "https://i.pximg.net/upload-large.jpg"}}})
        api = FakeApi()
        api.illust_detail = lambda image_id: Obj(illust=Obj(meta_pages=[], meta_single_page=None,
                                                              image_urls=Obj(large="https://i.pximg.net/illust-large.jpg")))
        with patch.object(worker.requests, "get") as get:
            images = worker.embedded_images(api, "one", 42, webview,
                                            "[uploadedimage:9] [pixivimage:123]")
        self.assertEqual("https://i.pximg.net/upload-large.jpg", images["[uploadedimage:9]"])
        self.assertEqual("https://i.pximg.net/illust-large.jpg", images["[pixivimage:123]"])
        get.assert_not_called()

    def test_uploaded_image_retries_ajax_when_webview_entry_is_incomplete(self):
        response = Obj(raise_for_status=lambda: None, json=lambda: {
            "body": {"textEmbeddedImages": {"9": {"urls": {"large": "https://i.pximg.net/from-ajax.jpg"}}}}})
        with patch.object(worker.requests, "get", return_value=response) as get:
            images = worker.embedded_images(FakeApi(), "one", 42,
                                            Obj(text_embedded_images={"9": {"urls": {}}}), "[uploadedimage:9]")
        self.assertEqual("https://i.pximg.net/from-ajax.jpg", images["[uploadedimage:9]"])
        get.assert_called_once()

    def test_missing_uploaded_image_does_not_block_other_novel_content(self):
        response = Obj(raise_for_status=lambda: None, json=lambda: {
            "body": {"textEmbeddedImages": None}})
        with patch.object(worker.requests, "get", return_value=response):
            with self.assertLogs("worker", level="WARNING") as logs:
                images = worker.embedded_images(FakeApi(), "one", 24225030, Obj(),
                                                "Text [uploadedimage:20350050] continues")
        self.assertEqual({}, images)
        self.assertIn("24225030", logs.output[0])

    def test_lookup_novel_by_id_only_returns_metadata(self):
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)):
            result = worker.lookup_pixiv_novel({"novel_id": 29769317, "refresh_token": "one"})
        self.assertEqual(29769317, result["novel_id"])
        self.assertIsNone(result["content"])
        self.assertEqual("Chapter A", result["title"])

    def test_multi_tag_and_author_filters(self):
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)):
            matching = worker.search_pixiv_novels({"keyword": "A", "tags": ["tag"],
                                                    "author_name": "AUTH", "refresh_token": "one"})
            missing = worker.search_pixiv_novels({"keyword": "A", "tags": ["tag", "other"],
                                                   "refresh_token": "one"})
            by_author = worker.search_pixiv_novels({"author_id": "7", "refresh_token": "one"})
            by_name = worker.search_pixiv_novels({"author_name": "author", "refresh_token": "one"})
        self.assertEqual([123], [item["novel_id"] for item in matching["novels"]])
        self.assertEqual([], missing["novels"])
        self.assertEqual([123], [item["novel_id"] for item in by_author["novels"]])
        self.assertEqual([123], [item["novel_id"] for item in by_name["novels"]])

    def test_author_search_exposes_candidates_and_never_chooses_a_namesake(self):
        users = Obj(user_previews=[Obj(user=Obj(id=i, name="Twin", account=str(i))) for i in [7, 9]])
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)), patch.object(
                worker, "call", return_value=users) as call:
            for target in ["users", "keyword"]:
                result = worker.search_pixiv_novels({"author_name": "Twin", "search_target": target,
                                                     "refresh_token": "one"})
                self.assertEqual(["7", "9"], [a["id"] for a in result["authors"]])
                self.assertEqual([], result["novels"])
            self.assertTrue(all(c.args[1] == "search_user" for c in call.call_args_list))

    def test_advanced_filters_match_same_item_and_nonadvancing_cursor_stops(self):
        row = Obj(id=101, title="test", tags=["A", Obj(name="猫", translated_name="cat"), "猫", None],
                  text_length=10, total_bookmarks=7, total_view=99, series=Obj(id=55, title="series"))
        page = Obj(novels=[row], next_url="https://example.test/?offset=30")
        options = {"kind": "series", "minLength": 10, "maxLength": 10, "anyTag": True, "minBookmarks": 7}
        query = {"offset": 30, "tags": ["b", "a"], "options": options, "refresh_token": "one"}
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)), patch.object(
                worker, "call", return_value=page) as call:
            result = worker.search_pixiv_novels(query)
            self.assertEqual("b OR a", call.call_args.args[2])
            self.assertFalse(result["has_next"])
            self.assertEqual(["A", "猫"], result["novels"][0]["tags"])
            self.assertEqual({"猫": "cat"}, result["novels"][0]["details"]["translations"])
            for change in [{"excludeTags": ["猫"]}, {"anyTag": False}, {"minLength": 11},
                           {"maxLength": 9}, {"minBookmarks": 8}, {"kind": "single"}]:
                self.assertFalse(worker.search_pixiv_novels(dict(query, options=options | change))["novels"])

    def test_series_preserves_chapter_tags_without_per_chapter_requests(self):
        page = Obj(novels=[Obj(id=1, title="one", tags=["A"], user=Obj(id=5, name="user")),
                           Obj(id=2, title="two")])
        with patch.object(worker, "clients", worker.PixivClientManager(api_factory=FakeApi)), patch.object(
                worker, "call", return_value=page) as call:
            chapters = worker.fetch_pixiv_series({"series_id": 77, "refresh_token": "one"})["chapters"]
            call.assert_called_once()
            self.assertEqual(["A"], chapters[0]["tags"])
            self.assertEqual("user", chapters[0]["author_name"])
            self.assertIsNone(chapters[1]["tags"])

    def test_limit_status_code_is_detected_even_without_an_error_body(self):
        error = worker.requests.HTTPError(response=Obj(status_code=429))
        self.assertEqual("RateLimitException", worker.classify(error).type)

    def test_403_is_ip_block_even_during_auth(self):
        failure = worker.classify(Exception("auth failed! check refresh_token. HTTP 403"))
        self.assertEqual("IpBlockedException", failure.type)
        self.assertTrue(failure.non_retryable)


class PayloadCodecTest(unittest.IsolatedAsyncioTestCase):
    async def test_encrypts_objects_and_leaves_alert_strings_readable(self):
        codec = PixivPayloadCodec("a-test-master-key-which-is-long-enough")
        token = Payload(metadata={"encoding": b"json/plain"}, data=b'{"refresh_token":"private-token"}')
        alert = Payload(metadata={"encoding": b"json/plain"}, data=b'"Pixiv IP blocked"')
        encrypted_token, unchanged_alert = await codec.encode([token, alert])
        self.assertEqual(b"binary/encrypted-pixiv-v1", encrypted_token.metadata["encoding"])
        self.assertNotIn(b"private-token", encrypted_token.data)
        self.assertEqual(alert, unchanged_alert)
        self.assertEqual([token, alert], await codec.decode([encrypted_token, unchanged_alert]))
        with self.assertRaises(Exception):
            await PixivPayloadCodec("another-master-key-long-enough").decode([encrypted_token])


if __name__ == "__main__":
    unittest.main()
