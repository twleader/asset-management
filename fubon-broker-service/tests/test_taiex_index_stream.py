from __future__ import annotations

import asyncio
import logging
import threading
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, datetime

import pytest
import websocket
from fastapi.testclient import TestClient
from fugle_marketdata.websocket.client import WebSocketClient

from fubon_broker_service.app import create_app
from fubon_broker_service.captures import StockPushConnection
from fubon_broker_service.sdk_gateway import SdkCallError, SdkGateway
from fubon_broker_service.taiex_index_stream import (
    TaiexIndexStream,
    TaiexIndexStreamError,
    normalize_vendor_message,
)

from helpers import TOKEN, ready_config
from stock_push_fixtures import wait_for


class FakeWebsocket:
    def __init__(self):
        self.callbacks = {}
        self.calls = []
        self.connected = threading.Event()
        self.subscribed = threading.Event()
        self.disconnected = threading.Event()

    def on(self, name, callback):
        self.callbacks[name] = callback

    def off(self, name, callback):
        if self.callbacks.get(name) == callback:
            self.callbacks.pop(name)
        self.calls.append(("off", name))

    def connect(self):
        self.calls.append("connect")
        self.connected.set()

    def subscribe(self, payload):
        self.calls.append(("subscribe", payload))
        self.callbacks["message"]({"event": "subscribed", "data": {**payload, "id": "channel"}})
        self.subscribed.set()

    def disconnect(self):
        self.calls.append("disconnect")
        self.disconnected.set()


class FakeGateway:
    session_generation = 1
    abort_index_connect = staticmethod(SdkGateway.abort_index_connect)

    def __init__(self):
        self.verify_calls = []
        self.websocket_calls = 0
        self.websocket = FakeWebsocket()

    def verify_taiex_index_symbol(self, symbol):
        self.verify_calls.append(symbol)

    def take_index_connection(self, symbol):
        if self.websocket_calls:
            self.websocket = FakeWebsocket()
        self.websocket_calls += 1
        return StockPushConnection(self.websocket, self.session_generation)


def test_non_secret_disabled_or_invalid_gate_never_reads_sdk(tmp_path):
    gateway = FakeGateway()
    stream = TaiexIndexStream(gateway, sleeper=lambda _seconds: None)

    with pytest.raises(TaiexIndexStreamError):
        stream.ensure_started(ready_config(tmp_path).load())
    with pytest.raises(TaiexIndexStreamError):
        stream.ensure_started(
            ready_config(
                tmp_path, taiex_index_stream_enabled="true", taiex_index_symbol="not a market symbol"
            ).load()
        )

    assert gateway.verify_calls == []
    assert gateway.websocket_calls == 0


def test_symbol_is_verified_then_one_readonly_subscription_starts(tmp_path):
    gateway = FakeGateway()
    stream = TaiexIndexStream(gateway, sleeper=lambda _seconds: None)
    config = ready_config(
        tmp_path, taiex_index_stream_enabled="true", taiex_index_symbol="IR0001"
    ).load()

    stream.ensure_started(config)
    assert gateway.websocket.subscribed.wait(timeout=1.0)
    assert gateway.verify_calls == ["IR0001"]
    assert gateway.websocket.calls[:2] == ["connect", ("subscribe", {"channel": "indices", "symbol": "IR0001"})]
    stream.shutdown()
    assert {call for call in gateway.websocket.calls if isinstance(call, tuple) and call[0] == "off"} == {
        ("off", "disconnect"), ("off", "error"), ("off", "message")
    }


def test_config_symbol_change_fails_closed_without_a_second_subscription(tmp_path):
    gateway = FakeGateway()
    stream = TaiexIndexStream(gateway, sleeper=lambda _seconds: None)
    first = ready_config(tmp_path, taiex_index_stream_enabled="true", taiex_index_symbol="IR0001").load()
    second = ready_config(tmp_path, taiex_index_stream_enabled="true", taiex_index_symbol="IR0002").load()

    stream.ensure_started(first)
    assert gateway.websocket.subscribed.wait(timeout=1.0)
    with pytest.raises(TaiexIndexStreamError, match="TAIEX_INDEX_SYMBOL_CHANGED"):
        stream.ensure_started(second)
    assert gateway.verify_calls == ["IR0001"]
    assert gateway.websocket_calls == 1
    stream.shutdown()


def test_disconnect_reconnects_and_resubscribes_exactly_the_configured_symbol(tmp_path):
    gateway = FakeGateway()
    stream = TaiexIndexStream(gateway, sleeper=lambda _seconds: None)
    config = ready_config(tmp_path, taiex_index_stream_enabled="true", taiex_index_symbol="IR0001").load()

    stream.ensure_started(config)
    assert gateway.websocket.subscribed.wait(timeout=1.0)
    first = gateway.websocket
    first.callbacks["disconnect"]()
    wait_for(lambda: gateway.websocket is not first and gateway.websocket.subscribed.is_set())
    for client in (first, gateway.websocket):
        assert client.calls.count("connect") == 1
        assert client.calls.count(("subscribe", {"channel": "indices", "symbol": "IR0001"})) == 1
    stream.shutdown()


def test_symbol_verification_failure_never_starts_websocket(tmp_path):
    class RejectingGateway(FakeGateway):
        def verify_taiex_index_symbol(self, _symbol):
            raise SdkCallError("TAIEX_INDEX_SYMBOL_UNVERIFIED", misconfigured=True)

    gateway = RejectingGateway()
    stream = TaiexIndexStream(gateway, sleeper=lambda _seconds: None)
    config = ready_config(
        tmp_path, taiex_index_stream_enabled="true", taiex_index_symbol="IR0001"
    ).load()

    with pytest.raises(TaiexIndexStreamError, match="TAIEX_INDEX_SYMBOL_UNVERIFIED"):
        stream.ensure_started(config)
    assert gateway.websocket_calls == 0


def test_normalizer_rejects_float_duplicate_unknown_and_wrong_identity():
    valid = '{"event":"data","channel":"indices","data":{"symbol":"IR0001","exchange":"TWSE","type":"INDEX","index":22345.67,"time":1724720400123456}}'
    event = normalize_vendor_message(valid, "IR0001")
    assert event is not None
    assert event.index == "22345.67"
    assert event.time == 1724720400123456

    assert normalize_vendor_message(
        '{"event":"data","channel":"indices","data":{"symbol":"IR0001","exchange":"TWSE","type":"INDEX","index":1.0,"index":2.0,"time":1724720400123456}}',
        "IR0001",
    ) is None
    assert normalize_vendor_message(
        {"event": "data", "channel": "indices", "data": {"symbol": "IR0001", "exchange": "TWSE", "type": "INDEX", "index": 22345.67, "time": 1724720400123456}},
        "IR0001",
    ) is None
    assert normalize_vendor_message(
        '{"event":"data","channel":"indices","data":{"symbol":"OTHER","exchange":"TWSE","type":"INDEX","index":"22345.67","time":1724720400123456}}',
        "IR0001",
    ) is None


def test_sse_uses_exact_normalized_payload_and_latest_replay(tmp_path):
    gateway = FakeGateway()
    stream = TaiexIndexStream(gateway, sleeper=lambda _seconds: None)
    stream.ensure_started(enabled(tmp_path))
    assert gateway.websocket.subscribed.wait(1)
    gateway.websocket.callbacks["message"](
        '{"event":"data","id":"channel","channel":"indices","data":{"symbol":"IR0001","exchange":"TWSE","type":"INDEX","index":22345.67,"time":1724720400123456}}'
    )

    async def first_frame():
        generator = stream.events()
        try:
            return await anext(generator)
        finally:
            await generator.aclose()

    frame = asyncio.run(asyncio.wait_for(first_frame(), 1))
    stream.shutdown()
    assert frame == (
        b'event: taiex-index\nid: 1724720400123456\ndata: '
        b'{"symbol":"IR0001","exchange":"TWSE","type":"INDEX","index":"22345.67","time":1724720400123456}\n\n'
    )


def enabled(tmp_path):
    return ready_config(tmp_path, taiex_index_stream_enabled="true", taiex_index_symbol="IR0001").load()


@pytest.mark.parametrize("mode", ["pre_open_error", "no_callback", "authenticating"])
def test_pinned_sdk_failure_exits_connect_and_replaces_client_without_leaked_spinner(
        tmp_path, monkeypatch, caplog, mode):
    # Exercise real 2.5.0rc5 connect(), including the unbounded PENDING loop.
    # Stub only network I/O and capture whether the owner really exited.
    old = WebSocketClient(url="wss://offline.invalid", sdk_token="not-real")
    entered = threading.Event()
    def offline(ws):
        entered.set()
        if mode == "pre_open_error":
            ws.on_error(ws, OSError("sensitive-upstream-detail"))
            ws.on_close(ws, None, None)
        elif mode == "authenticating":
            ws.on_open(ws)
    monkeypatch.setattr(websocket.WebSocketApp, "run_forever", offline)
    monkeypatch.setattr(websocket.WebSocketApp, "send", lambda *args: None)
    monkeypatch.setattr(old, "subscribe", lambda payload: pytest.fail("retired client subscribed"))
    gateway = FakeGateway()
    gateway.websocket = old
    stream = TaiexIndexStream(gateway, sleeper=lambda _: None)
    monkeypatch.setattr(stream, "_CALL_TIMEOUT", .15)
    caplog.set_level(logging.INFO, logger="uvicorn.error.taiex")
    try:
        stream.ensure_started(enabled(tmp_path))
        assert entered.wait(1)
        wait_for(lambda: gateway.websocket is not old and gateway.websocket.subscribed.is_set())
        assert sum(t.name == "fubon-taiex-socket" for t in threading.enumerate()) == 1
        assert "sensitive-upstream-detail" not in caplog.text
        assert "Fubon indices subscription ACK" in caplog.text
    finally:
        stream.shutdown()
    assert not any(t.name == "fubon-taiex-socket" for t in threading.enumerate())


@pytest.mark.parametrize("kind", ["missing", "wrong_symbol", "wrong_channel", "empty_id", "error", "idle"])
def test_unconfirmed_or_dead_subscription_reconnects_and_old_callback_cannot_publish(tmp_path, kind):
    gateway = FakeGateway()
    old = gateway.websocket
    now = [5.0]
    def subscribe(payload):
        old.subscribed.set()
        if kind == "missing":
            return
        ack = {**payload, "id": "channel"}
        if kind == "wrong_symbol":
            ack["symbol"] = "IX9999"
        if kind == "wrong_channel":
            ack["channel"] = "trades"
        if kind == "empty_id":
            ack["id"] = " "
        old.callbacks["message"]({"event": "error" if kind == "error" else "subscribed", "data": ack})
    callback = []
    def remember(payload):
        callback.append(old.callbacks["message"])
        subscribe(payload)
    old.subscribe = remember
    stream = TaiexIndexStream(gateway, monotonic=lambda: now[0], sleeper=lambda _: None)
    try:
        stream.ensure_started(enabled(tmp_path))
        assert old.subscribed.wait(1)
        if kind in ("missing", "idle"):
            wait_for(lambda: stream._attempt.phase == ("ACK" if kind == "missing" else "HEARTBEAT"))
            now[0] += 5 if kind == "missing" else 76
        wait_for(lambda: gateway.websocket is not old and gateway.websocket.subscribed.is_set())
        packet = {"event": "data", "channel": "indices", "id": "channel", "data": {
            "symbol": "IR0001", "exchange": "TWSE", "type": "INDEX",
            "index": "23456.78", "time": 1724720400000000,
        }}
        callback[0](packet)
        gateway.websocket.callbacks["message"]({**packet, "id": "wrong"})
        assert stream._latest is None
        gateway.websocket.callbacks["message"](packet)
        assert stream._latest.index == "23456.78"
        packet["data"]["index"] = "12345.67"
        gateway.websocket.callbacks["message"](packet)
        assert stream._latest.index == "23456.78"
    finally:
        stream.shutdown()


def test_late_connect_after_shutdown_cannot_subscribe_or_close_replacement(tmp_path):
    gateway = FakeGateway()
    old = gateway.websocket
    release = threading.Event()
    def connect():
        old.connected.set()
        release.wait(2)
    old.connect = connect
    stream = TaiexIndexStream(gateway)
    stream._CLEANUP_TIMEOUT = .1
    config = enabled(tmp_path)
    try:
        stream.ensure_started(config)
        assert old.connected.wait(1)
        stream.shutdown()
        stream.ensure_started(config)
        wait_for(lambda: gateway.websocket is not old and gateway.websocket.subscribed.is_set())
        release.set()
        assert old.disconnected.wait(1)
        assert not old.subscribed.is_set() and not gateway.websocket.disconnected.is_set()
    finally:
        release.set()
        stream.shutdown()


def test_only_one_start_and_stale_recovery_is_per_session_rate_limited(tmp_path):
    gateway = FakeGateway()
    now = [datetime(2026, 12, 21, 2, 15, tzinfo=UTC)]
    clock = [0.0]
    stream = TaiexIndexStream(gateway, monotonic=lambda: clock[0], now=lambda: now[0], sleeper=lambda _: None)
    config = enabled(tmp_path)
    try:
        with ThreadPoolExecutor(4) as pool:
            list(pool.map(stream.ensure_started, [config] * 4))
        assert gateway.websocket.subscribed.wait(1)
        assert gateway.verify_calls == ["IR0001"] and gateway.websocket_calls == 1
        stream.ensure_started(config, recover=True)
        wait_for(lambda: gateway.websocket_calls == 2 and gateway.websocket.subscribed.is_set())
        stream.ensure_started(config, recover=True)
        assert not stream._attempt.cancelled.is_set()
        clock[0] += 60
        gateway.websocket.callbacks["message"]({"event": "heartbeat", "data": {"time": 10}})
        clock[0] += 30
        now[0] = now[0].replace(hour=6)
        stream.ensure_started(config, recover=True)
        assert not stream._attempt.cancelled.is_set()
        now[0] = now[0].replace(hour=3)
        stream.ensure_started(config, recover=True)
        wait_for(lambda: gateway.websocket_calls == 3 and gateway.websocket.subscribed.is_set())
    finally:
        stream.shutdown()


def test_recovery_header_requires_authorized_exact_value_and_start_is_off_event_loop(tmp_path):
    calls = []
    class Probe:
        def ensure_started(self, config, *, recover):
            with pytest.raises(RuntimeError):
                asyncio.get_running_loop()
            calls.append(recover)
        async def events(self):
            yield b": end\n\n"
        def shutdown(self):
            pass
    loader = ready_config(tmp_path, taiex_index_stream_enabled="true", taiex_index_symbol="IR0001")
    path = "/internal/market-data/taiex-index/stream"
    token = ("X-Internal-Service-Token", TOKEN)
    recover = ("X-Taiex-Recover", "stale")
    with TestClient(create_app(config_loader=loader, taiex_index_stream=Probe())) as client:
        assert client.get(path, headers=[recover]).status_code == 401
        assert client.get(path, headers=[token, recover, recover]).status_code == 400
        assert client.get(path, headers=[token, ("X-Taiex-Recover", "anything")]).status_code == 400
        assert client.get(path, headers=[token]).status_code == 200
        assert client.get(path, headers=[token, recover]).status_code == 200
        assert calls == [False, True]


def test_subscribe_timeout_retains_capacity_and_ignores_delayed_ack(tmp_path):
    gateway = FakeGateway()
    old = gateway.websocket
    release = threading.Event()
    now = [0.0]
    stream = TaiexIndexStream(gateway, monotonic=lambda: now[0], sleeper=lambda _: None)
    stream._CLEANUP_TIMEOUT = .1

    def block(payload):
        old.subscribed.set()
        release.wait(2)
        old.callbacks["message"]({"event": "subscribed", "data": {**payload, "id": "retired"}})

    old.subscribe = block
    try:
        stream.ensure_started(enabled(tmp_path))
        assert old.subscribed.wait(1)
        now[0] += 5
        wait_for(lambda: gateway.websocket is not old and gateway.websocket.subscribed.is_set())
        assert not stream._slots.acquire(blocking=False)  # timed-out subscribe still occupies its slot
        release.set()
        assert old.disconnected.wait(1)
        assert stream._attempt.channel_id == "channel" and not stream._attempt.cancelled.is_set()
    finally:
        release.set()
        stream.shutdown()


def test_shutdown_during_verification_prevents_late_start(tmp_path):
    gateway = FakeGateway()
    entered = threading.Event()
    release = threading.Event()
    stream = TaiexIndexStream(gateway)

    def verify(symbol):
        entered.set()
        release.wait(2)

    gateway.verify_taiex_index_symbol = verify
    with ThreadPoolExecutor(1) as pool:
        start = pool.submit(stream.ensure_started, enabled(tmp_path))
        assert entered.wait(1)
        stream.shutdown()
        release.set()
        with pytest.raises(TaiexIndexStreamError, match="SERVICE_SHUTDOWN"):
            start.result(timeout=1)
    assert gateway.websocket_calls == 0 and stream._worker is None
