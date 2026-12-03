import threading
import time
import unittest

from traffic_control import TrafficController


class FakeRedis:
    def __init__(self, requests_per_minute=600, max_concurrent=1):
        self.values = {b"requests_per_minute": str(requests_per_minute).encode(),
                       b"max_concurrent": str(max_concurrent).encode()}

    def hgetall(self, key):
        self.key = key
        return self.values.copy()


class TrafficControllerTest(unittest.TestCase):
    def test_reads_updated_limits_without_restart(self):
        redis = FakeRedis()
        control = TrafficController(redis, refresh_seconds=0.01)
        with control.request():
            self.assertEqual((600, 1), (control.requests_per_minute, control.max_concurrent))
        redis.values[b"requests_per_minute"] = b"300"
        redis.values[b"max_concurrent"] = b"3"
        time.sleep(0.02)
        with control.request():
            self.assertEqual(300, control.requests_per_minute)
            self.assertEqual(3, control.max_concurrent)

    def test_limits_concurrent_requests(self):
        control = TrafficController(FakeRedis(), refresh_seconds=0.01)
        entered = threading.Event()
        finished = threading.Event()

        def second_request():
            with control.request():
                entered.set()
            finished.set()

        with control.request():
            thread = threading.Thread(target=second_request)
            thread.start()
            self.assertFalse(entered.wait(0.05))
        self.assertTrue(finished.wait(1))
        thread.join()

    def test_spaces_request_starts(self):
        control = TrafficController(FakeRedis(), refresh_seconds=0.01)
        with control.request():
            first = time.monotonic()
        with control.request():
            second = time.monotonic()
        self.assertGreaterEqual(second - first, 0.09)

    def test_redis_failure_does_not_allow_requests(self):
        class BrokenRedis:
            def hgetall(self, key):
                raise ConnectionError("redis unavailable")

        control = TrafficController(BrokenRedis())
        with self.assertRaises(ConnectionError):
            with control.request():
                pass


if __name__ == "__main__":
    unittest.main()
