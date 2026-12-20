from __future__ import annotations

import asyncio
import json
import logging
import queue
import threading
import time
from collections.abc import AsyncIterator, Callable
from dataclasses import dataclass, field
from datetime import datetime, time as local_time
from decimal import Decimal

from .captures import StockPushConnection
from .config_values import ConfigSnapshot
from .errors import SdkCallError
from .normalization import TAIPEI, utc_now
from .numeric import NumericError, canonical_decimal
from .ports import IndexStreamGateway


logger = logging.getLogger("uvicorn.error.taiex")

_REQUIRED_FIELDS = frozenset({"symbol", "exchange", "type", "index", "time"})
_MAX_TIME_MICROS = 9_223_372_036_854_775_807


class TaiexIndexStreamError(RuntimeError):
    """A sanitized reason suitable for the internal SSE endpoint."""

    def __init__(self, reason: str) -> None:
        super().__init__(reason)
        self.reason = reason


@dataclass(frozen=True)
class TaiexIndexEvent:
    symbol: str
    exchange: str
    type: str
    index: str
    time: int

    def sse_bytes(self) -> bytes:
        payload = json.dumps(
            {
                "symbol": self.symbol,
                "exchange": self.exchange,
                "type": self.type,
                "index": self.index,
                "time": self.time,
            },
            ensure_ascii=True,
            separators=(",", ":"),
        )
        return f"event: taiex-index\nid: {self.time}\ndata: {payload}\n\n".encode("utf-8")


def normalize_vendor_message(message: object, configured_symbol: str) -> TaiexIndexEvent | None:
    """Reject raw/ambiguous SDK payloads before they can reach an SSE subscriber."""

    envelope = _decode_message(message)
    if not isinstance(envelope, dict):
        return None
    if envelope.get("event") != "data" or envelope.get("channel") != "indices":
        return None
    data = envelope.get("data")
    if not isinstance(data, dict) or set(data) != _REQUIRED_FIELDS:
        return None
    symbol = data.get("symbol")
    exchange = data.get("exchange")
    event_type = data.get("type")
    if symbol != configured_symbol or exchange != "TWSE" or event_type != "INDEX":
        return None
    try:
        index = _canonical_vendor_decimal(data.get("index"))
        micros = _positive_microseconds(data.get("time"))
    except (NumericError, ValueError, TypeError):
        return None
    return TaiexIndexEvent(symbol, exchange, event_type, index, micros)


def _decode_message(message: object) -> dict[str, object] | None:
    if isinstance(message, str):
        try:
            decoded = json.loads(
                message,
                parse_float=str,
                parse_int=str,
                object_pairs_hook=_reject_duplicate_pairs,
            )
        except (TypeError, ValueError, RecursionError):
            return None
        return decoded if isinstance(decoded, dict) else None
    return message if isinstance(message, dict) else None


def _reject_duplicate_pairs(pairs: list[tuple[str, object]]) -> dict[str, object]:
    result: dict[str, object] = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate field")
        result[key] = value
    return result


def _canonical_vendor_decimal(value: object) -> str:
    # A float supplied by an SDK object has already lost its original provider representation.
    if isinstance(value, float) or isinstance(value, bool) or value is None:
        raise NumericError("INVALID_DECIMAL")
    if isinstance(value, Decimal):
        raw = str(value)
    elif isinstance(value, (str, int)):
        raw = str(value)
    else:
        raise NumericError("INVALID_DECIMAL")
    if not raw or raw.startswith("+") or raw.startswith("0") and len(raw) > 1 and raw[1] != ".":
        raise NumericError("NON_CANONICAL_DECIMAL")
    # canonical_decimal additionally rejects exponent/non-finite/non-positive and bounds precision/scale.
    canonical = canonical_decimal(raw, positive=True)
    if canonical != raw:
        raise NumericError("NON_CANONICAL_DECIMAL")
    return canonical


def _positive_microseconds(value: object) -> int:
    if isinstance(value, bool):
        raise ValueError("INVALID_TIME")
    if isinstance(value, int):
        text = str(value)
    elif isinstance(value, str):
        text = value
    else:
        raise ValueError("INVALID_TIME")
    if not text or not text.isascii() or not text.isdecimal() or text.startswith("0"):
        raise ValueError("INVALID_TIME")
    parsed = int(text)
    if parsed <= 0 or parsed > _MAX_TIME_MICROS:
        raise ValueError("INVALID_TIME")
    return parsed


@dataclass(eq=False)
class _Attempt:
    """One connection generation. An invalidated attempt can never be reactivated."""

    symbol: str
    cancelled: threading.Event = field(default_factory=threading.Event)
    connection: StockPushConnection | None = None
    connect_done: threading.Event = field(default_factory=threading.Event)
    phase: str = "INIT"
    deadline: float = float("inf")
    channel_id: str | None = None
    reason: str = "CONNECTION_FAILED"

    def cancel(self, reason: str) -> None:
        if not self.cancelled.is_set():
            self.reason = reason
            self.cancelled.set()


class TaiexIndexStream:
    """One read-only official indices subscription with in-memory SSE fan-out only."""

    _BACKOFF_SECONDS = (0.5, 1.0, 2.0, 5.0, 10.0, 30.0)
    _CALL_TIMEOUT = 5.0
    _CLEANUP_TIMEOUT = 2.0
    _HEARTBEAT_TIMEOUT = 75.0
    _RECOVERY_INTERVAL = 90.0
    _QUEUE_SIZE = 16

    def __init__(
        self,
        gateway: IndexStreamGateway,
        *,
        sleeper: Callable[[float], None] = time.sleep,
        thread_factory: Callable[..., threading.Thread] = threading.Thread,
        monotonic: Callable[[], float] = time.monotonic,
        now: Callable[[], datetime] = utc_now,
    ) -> None:
        self._gateway = gateway
        self._sleeper = sleeper
        self._thread_factory = thread_factory
        self._monotonic, self._now = monotonic, now
        self._start_lock = threading.Lock()
        self._lock = threading.RLock()
        # One live attempt and at most one delayed cleanup. A timed-out
        # owner retains its slot until its last native call actually exits.
        self._slots = threading.BoundedSemaphore(2)
        self._stop = threading.Event()
        self._attempt: _Attempt | None = None
        self._last_recovery: float | None = None
        self._lifecycle = 0
        self._worker: threading.Thread | None = None
        self._symbol: str | None = None
        self._latest: TaiexIndexEvent | None = None
        self._subscribers: set[queue.Queue[TaiexIndexEvent]] = set()

    @staticmethod
    def configured(config: ConfigSnapshot) -> bool:
        return bool(
            config.enabled
            and config.state == "READY"
            and config.taiex_index_stream_enabled
            and config.taiex_index_symbol
            and config.taiex_index_stream_reason is None
        )

    @staticmethod
    def configuration_reason(config: ConfigSnapshot) -> str:
        if not config.enabled:
            return "DISABLED"
        if config.state != "READY":
            return config.reason or "MISCONFIGURED"
        if config.taiex_index_stream_reason:
            return config.taiex_index_stream_reason
        if not config.taiex_index_stream_enabled:
            return "TAIEX_INDEX_STREAM_DISABLED"
        if not config.taiex_index_symbol:
            return "INVALID_TAIEX_INDEX_SYMBOL"
        return "MISCONFIGURED"

    def ensure_started(self, config: ConfigSnapshot, *, recover: bool = False) -> None:
        if not self.configured(config):
            raise TaiexIndexStreamError(self.configuration_reason(config))
        symbol = config.taiex_index_symbol
        assert symbol is not None
        with self._lock:
            lifecycle = self._lifecycle
        # Verification may perform bounded SDK I/O. Never hold the callback
        # lock during it or allow concurrent consumers to start two workers.
        with self._start_lock:
            with self._lock:
                if lifecycle != self._lifecycle:
                    raise TaiexIndexStreamError("SERVICE_SHUTDOWN")
                if self._worker is not None and self._worker.is_alive():
                    if self._symbol != symbol:
                        raise TaiexIndexStreamError("TAIEX_INDEX_SYMBOL_CHANGED")
                    if recover:
                        self._recover_locked()
                    return
            try:
                self._gateway.verify_taiex_index_symbol(symbol)
            except SdkCallError as exc:
                raise TaiexIndexStreamError(exc.reason) from None
            with self._lock:
                if lifecycle != self._lifecycle:
                    raise TaiexIndexStreamError("SERVICE_SHUTDOWN")
                self._stop = threading.Event()
                self._symbol = symbol
                self._worker = self._thread_factory(
                    target=self._run, args=(self._stop, symbol), name="fubon-taiex-index-stream", daemon=True
                )
                self._worker.start()

    def _recover_locked(self) -> None:
        # Java supplies the known trading-calendar decision. Never queue a
        # signal across a session boundary, client replacement or shutdown.
        local = self._now().astimezone(TAIPEI)
        if local.weekday() >= 5 or not local_time(9) <= local.time() < local_time(13, 30):
            return
        attempt = self._attempt
        now = self._monotonic()
        if attempt is None or attempt.cancelled.is_set():
            return
        if self._last_recovery is None or now - self._last_recovery >= self._RECOVERY_INTERVAL:
            self._last_recovery = now
            attempt.cancel("SOURCE_STALE")

    async def events(self) -> AsyncIterator[bytes]:
        subscriber: queue.Queue[TaiexIndexEvent] = queue.Queue(maxsize=self._QUEUE_SIZE)
        with self._lock:
            stop = self._stop
            if self._latest is not None:
                subscriber.put_nowait(self._latest)
            self._subscribers.add(subscriber)
        try:
            while not stop.is_set():
                with self._lock:
                    if not subscriber.empty() and self._attempt and self._active_locked(self._attempt):
                        frame = subscriber.get_nowait().sse_bytes()
                    else:
                        frame = None
                if frame is None:
                    await asyncio.sleep(0.1)
                else:
                    yield frame
        finally:
            with self._lock:
                self._subscribers.discard(subscriber)

    def shutdown(self) -> None:
        with self._lock:
            self._lifecycle += 1
            self._stop.set()
            if self._attempt:
                self._attempt.cancel("SHUTDOWN")
            worker, self._worker = self._worker, None
            self._attempt = self._latest = self._last_recovery = None
            self._subscribers.clear()
        if worker is not None:
            worker.join(timeout=self._CLEANUP_TIMEOUT)

    def _active_locked(self, attempt: _Attempt) -> bool:
        if self._attempt is not attempt or attempt.cancelled.is_set():
            return False
        if attempt.connection and self._gateway.session_generation != attempt.connection.generation:
            attempt.cancel("SESSION_CHANGED")
        elif self._monotonic() >= attempt.deadline:
            attempt.cancel(attempt.phase + "_TIMEOUT")
        return not attempt.cancelled.is_set()

    def _run(self, stop: threading.Event, symbol: str) -> None:
        backoff = 0
        while not stop.is_set():
            if self._slots.acquire(blocking=False):
                attempt = _Attempt(symbol)
                with self._lock:
                    if stop.is_set():
                        self._slots.release()
                        return
                    self._attempt = attempt
                owner = threading.Thread(target=self._own_socket, args=(attempt,), daemon=True,
                                         name="fubon-taiex-socket")
                owner.start()
                while not attempt.cancelled.wait(0.05):
                    with self._lock:
                        if not self._active_locked(attempt):
                            break
                with self._lock:
                    if self._attempt is attempt:
                        self._attempt = self._latest = None
                        for subscriber in self._subscribers:
                            while not subscriber.empty():
                                subscriber.get_nowait()
                # disconnect() alone resets PENDING. Let the revoked connect
                # unwind first; only its owner may perform final disconnect.
                cleanup_deadline = time.monotonic() + self._CLEANUP_TIMEOUT
                while (attempt.phase == "CONNECT" and attempt.connection and not attempt.connect_done.is_set()
                       and time.monotonic() < cleanup_deadline):
                    self._gateway.abort_index_connect(attempt.connection.client)
                    attempt.connect_done.wait(0.05)
                owner.join(max(0, cleanup_deadline - time.monotonic()))
                if owner.is_alive():
                    logger.warning("Fubon indices cleanup delayed reason=OWNER_TIMEOUT")
                if stop.is_set():
                    return
                logger.warning("Fubon indices reconnect reason=%s", attempt.reason)
                if attempt.channel_id:
                    backoff = 0
            else:
                logger.warning("Fubon indices unavailable reason=OWNER_CAPACITY")
            delay = self._BACKOFF_SECONDS[min(backoff, len(self._BACKOFF_SECONDS) - 1)]
            backoff += 1
            if self._sleeper is time.sleep:
                stop.wait(delay)
            else:
                self._sleeper(delay)

    def _own_socket(self, attempt: _Attempt) -> None:
        client = None
        callbacks = {
            "disconnect": lambda *_args: attempt.cancel("DISCONNECTED"),
            "error": lambda *_args: attempt.cancel("SDK_ERROR"),
            "message": lambda message, *_args: self._on_message(attempt, message),
        }
        try:
            connection = self._gateway.take_index_connection(attempt.symbol)
            client = connection.client
            with self._lock:
                attempt.connection = connection
                if not self._active_locked(attempt):
                    return
                for name, callback in callbacks.items():
                    client.on(name, callback)
                attempt.phase = "CONNECT"
                attempt.deadline = self._monotonic() + self._CALL_TIMEOUT
            try:
                client.connect()
            finally:
                attempt.connect_done.set()
            with self._lock:
                if not self._active_locked(attempt):
                    return
                attempt.phase = "SUBSCRIBE"
                attempt.deadline = self._monotonic() + self._CALL_TIMEOUT
            client.subscribe({"channel": "indices", "symbol": attempt.symbol})
            with self._lock:
                if not self._active_locked(attempt):
                    return
                if attempt.channel_id is None:
                    attempt.phase = "ACK"
                else:
                    self._live_locked(attempt)
            attempt.cancelled.wait()
        except Exception:
            attempt.cancel(attempt.phase + "_FAILED")
        finally:
            attempt.cancel("RETIRED")
            if client is not None:
                for name, callback in callbacks.items():
                    try:
                        client.off(name, callback)
                    except Exception:
                        pass
                try:
                    client.disconnect()
                except Exception:
                    logger.warning("Fubon indices cleanup failed reason=DISCONNECT_FAILED")
            self._slots.release()

    def _live_locked(self, attempt: _Attempt) -> None:
        attempt.phase = "HEARTBEAT"
        attempt.deadline = self._monotonic() + self._HEARTBEAT_TIMEOUT

    def _on_message(self, attempt: _Attempt, message: object) -> None:
        envelope = _decode_message(message)
        if envelope is None:
            return
        kind = envelope.get("event")
        with self._lock:
            if not self._active_locked(attempt):
                return
            if kind in ("error", "unsubscribed"):
                attempt.cancel("PROVIDER_REJECTED")
                return
            if kind == "subscribed":
                row = envelope.get("data")
                if isinstance(row, list) and len(row) == 1:
                    row = row[0]
                if (attempt.phase not in ("SUBSCRIBE", "ACK") or not isinstance(row, dict)
                        or row.get("channel") != "indices" or row.get("symbol") != attempt.symbol
                        or not isinstance(row.get("id"), str) or not row["id"].strip()):
                    attempt.cancel("INVALID_ACK")
                    return
                attempt.channel_id = row["id"]
                if attempt.phase == "ACK":
                    self._live_locked(attempt)
                logger.info("Fubon indices subscription ACK")
                return
            if attempt.channel_id is None:
                return
            if kind in ("pong", "heartbeat"):
                if attempt.phase == "HEARTBEAT":
                    self._live_locked(attempt)
                return
            if envelope.get("id") != attempt.channel_id:
                return
            event = normalize_vendor_message(envelope, attempt.symbol)
            if event is None:
                return
            if self._latest and event.time <= self._latest.time:
                # Only a byte-equivalent replay can be useful (DB-first cache
                # repair); it must not count as fresh data or change the quote.
                if event != self._latest:
                    return
            else:
                if attempt.phase == "HEARTBEAT":
                    self._live_locked(attempt)
                self._latest = event
            for subscriber in self._subscribers:
                if subscriber.full():
                    subscriber.get_nowait()
                subscriber.put_nowait(event)
