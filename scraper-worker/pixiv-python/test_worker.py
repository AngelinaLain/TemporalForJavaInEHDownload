import unittest
from types import SimpleNamespace as Obj
from unittest.mock import patch

import worker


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


class WorkerTest(unittest.TestCase):
    def test_clients_are_cached_per_token_and_proxy_is_only_on_api(self):
        FakeApi.instances.clear()
        manager = worker.PixivClientManager("http://10.10.10.32:7893", FakeApi)
        first, user_id, name = manager.get("one")
        self.assertEqual((user_id, name), ("7", "author"))
        self.assertIs(first, manager.get("one")[0])
        self.assertIsNot(first, manager.get("two")[0])
        self.assertEqual(1, first.auth_count)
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

    def test_403_is_ip_block_even_during_auth(self):
        failure = worker.classify(Exception("auth failed! check refresh_token. HTTP 403"))
        self.assertEqual("IpBlockedException", failure.type)
        self.assertTrue(failure.non_retryable)


if __name__ == "__main__":
    unittest.main()
