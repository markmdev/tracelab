import argparse
import itertools
import json
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

API_URL = "https://api.anthropic.com/v1/messages"
PRICES_PER_MTOK = {
    "claude-sonnet-5-5": (2.0, 10.0),
    "claude-opus-5-5": (5.0, 25.0),
}
CHARS_PER_TOKEN_FLOOR = 3.0


def mask(request_id):
    if not request_id:
        return "unavailable"
    return f"{request_id[:8]}…{request_id[-4:]}"


class MalformedReply(Exception):
    pass


class Ledger:
    def __init__(self, path, budget_usd, max_calls):
        self.path = path
        self.budget = budget_usd
        self.max_calls = max_calls
        self.lock = threading.Lock()
        self.entries = []
        self.in_flight = {}
        self.tickets = itertools.count(1)

    @property
    def spent(self):
        return sum(e["cost_usd"] for e in self.entries)

    def reserve(self, worst_case):
        with self.lock:
            if len(self.entries) + len(self.in_flight) >= self.max_calls:
                return None, f"call cap of {self.max_calls} reached"
            held = sum(self.in_flight.values())
            if self.spent + held + worst_case > self.budget:
                return None, f"estimated spend limit: spent ${self.spent:.4f} + in flight ${held:.4f} + this call's estimated worst case ${worst_case:.4f} exceeds ${self.budget:.2f}"
            ticket = next(self.tickets)
            self.in_flight[ticket] = worst_case
            return ticket, None

    def settle(self, ticket, entry):
        with self.lock:
            del self.in_flight[ticket]
            self.entries.append(entry)
            with open(self.path, "w") as f:
                json.dump({"estimated_limit_usd": self.budget, "spent_usd": self.spent, "calls": self.entries}, f, indent=2)


def parse_request(raw):
    req = json.loads(raw)
    if not isinstance(req, dict) or not isinstance(req.get("system", ""), str) or not isinstance(req.get("messages"), list):
        raise ValueError("expected an object with a string system prompt and a messages list")
    if not all(isinstance(m, dict) and isinstance(m.get("content"), str) for m in req["messages"]):
        raise ValueError("every message needs string content")
    return req


def parse_reply(raw):
    try:
        data = json.loads(raw)
    except ValueError as e:
        raise MalformedReply(f"provider reply is not JSON: {e}")
    if not isinstance(data, dict) or not isinstance(data.get("content"), list) or not isinstance(data.get("usage"), dict):
        raise MalformedReply("provider reply has no content list or usage object")
    blocks = data["content"]
    if not all(isinstance(b, dict) for b in blocks) or not all(isinstance(b.get("text"), str) for b in blocks if b.get("type") == "text"):
        raise MalformedReply("provider reply has malformed content blocks")
    usage = data["usage"]
    tokens = (usage.get("input_tokens"), usage.get("output_tokens"))
    if not all(isinstance(t, int) and not isinstance(t, bool) and t >= 0 for t in tokens):
        raise MalformedReply("provider reply has no token counts")
    return data


def make_handler(key, ledger):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            return

        def reply(self, code, payload):
            body = json.dumps(payload).encode()
            self.send_response(code)
            self.send_header("content-type", "application/json")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_POST(self):
            if self.path != "/v1/repair":
                return self.reply(404, {"error": "unknown route"})
            try:
                req = parse_request(self.rfile.read(int(self.headers.get("content-length", "0"))))
                max_tokens = min(int(req.get("max_tokens", 700)), 800)
            except (ValueError, TypeError) as e:
                return self.reply(400, {"error": f"bad request: {e}"})
            model = req.get("model")
            if model not in PRICES_PER_MTOK:
                return self.reply(400, {"error": f"model {model} is not allowlisted"})
            prompt_chars = len(req.get("system", "")) + sum(len(m["content"]) for m in req["messages"])
            price_in, price_out = PRICES_PER_MTOK[model]
            worst = (prompt_chars / CHARS_PER_TOKEN_FLOOR) * price_in / 1e6 + max_tokens * price_out / 1e6
            ticket, refusal = ledger.reserve(worst)
            if refusal:
                return self.reply(402, {"error": refusal})
            # WHY: Sonnet 5.5 thinks adaptively by default and rejects {"type": "disabled"}; "between_tools" is its no-thinking mode.
            payload = {"model": model, "max_tokens": max_tokens, "thinking": {"type": "between_tools"}, "system": req.get("system", ""), "messages": req["messages"]}
            upstream = urllib.request.Request(
                API_URL,
                data=json.dumps(payload).encode(),
                headers={"x-api-key": key, "anthropic-version": "2023-06-01", "content-type": "application/json"},
                method="POST",
            )
            started = time.time()

            def uncertain(status, error):
                ledger.settle(ticket, {"request_id_masked": "unavailable", "model": model, "status": status, "cost_usd": round(worst, 6), "usage": "unknown, charged at the estimated worst case", "error": error})

            try:
                with urllib.request.urlopen(upstream, timeout=18) as resp:
                    request_id = resp.headers.get("request-id", "")
                    data = parse_reply(resp.read())
            except urllib.error.HTTPError as e:
                detail = e.read().decode(errors="replace")[:300]
                ledger.settle(ticket, {"request_id_masked": mask(e.headers.get("request-id", "")), "model": model, "status": e.code, "cost_usd": 0.0, "error": detail})
                return self.reply(502, {"error": f"provider HTTP {e.code}", "detail": detail})
            except MalformedReply as e:
                uncertain(200, str(e))
                return self.reply(502, {"error": str(e)})
            except (urllib.error.URLError, OSError) as e:
                uncertain(None, str(e))
                return self.reply(504, {"error": f"provider unreachable or timed out: {e}"})
            except BaseException as e:
                uncertain(None, repr(e))
                raise
            usage = data["usage"]
            cost = usage["input_tokens"] * price_in / 1e6 + usage["output_tokens"] * price_out / 1e6
            text = "".join(block["text"] for block in data["content"] if block.get("type") == "text")
            entry = {
                "request_id_masked": mask(request_id),
                "model": data.get("model", model),
                "input_tokens": usage["input_tokens"],
                "output_tokens": usage["output_tokens"],
                "cost_usd": round(cost, 6),
                "provider_seconds": round(time.time() - started, 3),
                "stop_reason": data.get("stop_reason"),
                "content_types": [block.get("type") for block in data["content"]],
            }
            ledger.settle(ticket, entry)
            return self.reply(200, {"text": text, "model": entry["model"], "request_id_masked": entry["request_id_masked"], "input_tokens": entry["input_tokens"], "output_tokens": entry["output_tokens"], "cost_usd": entry["cost_usd"], "stop_reason": entry["stop_reason"], "spent_usd": round(ledger.spent, 6)})

    return Handler


def main():
    p = argparse.ArgumentParser(description="Loopback-only relay for TRACELAB live repair trials, with a call cap and an estimated spend limit.")
    p.add_argument("--key-file", required=True)
    p.add_argument("--budget-usd", type=float, required=True, help="estimated spend limit; worst cases use a characters-per-token floor, so this is not a guaranteed ceiling")
    p.add_argument("--max-calls", type=int, default=9)
    p.add_argument("--port", type=int, default=8787)
    p.add_argument("--ledger", required=True)
    args = p.parse_args()
    with open(args.key_file) as f:
        key = f.read().strip()
    ledger = Ledger(args.ledger, args.budget_usd, args.max_calls)
    server = ThreadingHTTPServer(("127.0.0.1", args.port), make_handler(key, ledger))
    print(f"relay listening on 127.0.0.1:{args.port}, estimated spend limit ${args.budget_usd:.2f}, max {args.max_calls} calls", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
