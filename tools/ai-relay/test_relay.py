import http.client
import json
import os
import tempfile
import threading
import unittest
from http.server import ThreadingHTTPServer
from unittest import mock

import relay

MODEL = "claude-sonnet-5-5"


class FakeResponse:
    def __init__(self, body, request_id="req_0123456789abcdef"):
        self.body = body
        self.headers = {"request-id": request_id}

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def read(self):
        return self.body


def good_body():
    return json.dumps({
        "model": MODEL,
        "content": [{"type": "text", "text": '{"x": 1, "y": 2, "rotation": 0}'}],
        "usage": {"input_tokens": 100, "output_tokens": 20},
        "stop_reason": "end_turn",
    }).encode()


class FakeProvider:
    def __init__(self, outcome):
        self.outcome = outcome
        self.calls = 0
        self.entered = threading.Event()
        self.release = threading.Event()

    def __call__(self, request, timeout):
        self.calls += 1
        self.entered.set()
        assert self.release.wait(5), "test never released the provider"
        return self.outcome()


class RelayTest(unittest.TestCase):
    def start(self, provider, budget_usd=10.0, max_calls=9):
        directory = tempfile.mkdtemp()
        self.ledger_path = os.path.join(directory, "ledger.json")
        self.ledger = relay.Ledger(self.ledger_path, budget_usd, max_calls)
        patch = mock.patch.object(relay.urllib.request, "urlopen", provider)
        patch.start()
        self.addCleanup(patch.stop)
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), relay.make_handler("test-key", self.ledger))
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def post(self, body=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.server.server_address[1], timeout=10)
        payload = body if body is not None else json.dumps({"model": MODEL, "max_tokens": 700, "system": "s", "messages": [{"role": "user", "content": "place R1"}]})
        conn.request("POST", "/v1/repair", payload, {"content-type": "application/json"})
        resp = conn.getresponse()
        status, data = resp.status, json.loads(resp.read())
        conn.close()
        return status, data

    def first_in_flight(self, provider):
        result = {}
        thread = threading.Thread(target=lambda: result.update(zip(("status", "body"), self.post())))
        thread.start()
        self.assertTrue(provider.entered.wait(5))
        return thread, result

    def test_second_request_is_refused_while_the_only_call_is_in_flight(self):
        provider = FakeProvider(lambda: FakeResponse(good_body()))
        self.start(provider, max_calls=1)
        thread, first = self.first_in_flight(provider)
        status, body = self.post()
        provider.release.set()
        thread.join(5)
        self.assertEqual(402, status, body)
        self.assertEqual(200, first["status"])
        self.assertEqual(1, provider.calls)

    def test_a_timed_out_call_still_uses_up_the_ledger(self):
        def timeout():
            raise TimeoutError("timed out")

        provider = FakeProvider(timeout)
        self.start(provider, max_calls=1)
        thread, first = self.first_in_flight(provider)
        during, _ = self.post()
        provider.release.set()
        thread.join(5)
        after, _ = self.post()
        self.assertEqual(504, first["status"])
        self.assertEqual((402, 402), (during, after))
        self.assertEqual(1, provider.calls)

    def test_a_timed_out_call_is_charged_at_its_worst_case_estimate(self):
        def timeout():
            raise TimeoutError("timed out")

        provider = FakeProvider(timeout)
        provider.release.set()
        self.start(provider, budget_usd=0.012, max_calls=9)
        self.assertEqual(504, self.post()[0])
        self.assertEqual(402, self.post()[0])
        self.assertEqual(1, provider.calls)
        with open(self.ledger_path) as f:
            self.assertGreater(json.load(f)["spent_usd"], 0.0)

    def test_budget_reservation_holds_while_the_first_call_is_in_flight(self):
        provider = FakeProvider(lambda: FakeResponse(good_body()))
        self.start(provider, budget_usd=0.012, max_calls=9)
        thread, first = self.first_in_flight(provider)
        status, _ = self.post()
        provider.release.set()
        thread.join(5)
        self.assertEqual(402, status)
        self.assertEqual(200, first["status"])
        self.assertEqual(1, provider.calls)

    def test_malformed_provider_reply_is_a_clean_error(self):
        for body in (b"not json", b'{"content": "oops"}', b"[]", b'{"content": [{"type": "text", "text": 7}], "usage": {"input_tokens": "many"}}'):
            with self.subTest(body=body):
                provider = FakeProvider(lambda: FakeResponse(body))
                provider.release.set()
                self.start(provider)
                status, data = self.post()
                self.assertEqual(502, status)
                self.assertIn("error", data)

    def test_malformed_client_request_is_a_clean_error(self):
        provider = FakeProvider(lambda: FakeResponse(good_body()))
        provider.release.set()
        self.start(provider)
        for body in ("not json", json.dumps({"model": MODEL}), json.dumps({"model": MODEL, "messages": "x"})):
            with self.subTest(body=body):
                status, data = self.post(body)
                self.assertEqual(400, status)
                self.assertIn("error", data)
        self.assertEqual(0, provider.calls)


if __name__ == "__main__":
    unittest.main()
