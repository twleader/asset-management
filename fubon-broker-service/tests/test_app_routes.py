from __future__ import annotations

import json
import logging
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

import fubon_broker_service.app as app_module
from fubon_broker_service.app import create_app
from fubon_broker_service.bank_balance import BankBalanceError
from fubon_broker_service.config import ConfigLoader
from fubon_broker_service.etf_holdings import EtfHoldingsService
from fubon_broker_service.portfolio import PortfolioService
from fubon_broker_service.realized_gain import RealizedGainError
from fubon_broker_service.redaction import redact, redact_mapping
from fubon_broker_service.sdk_gateway import AccountingPair, SdkCallError, SelectedAccount
from fubon_broker_service.settlement import SettlementError
from fubon_broker_service.trades import TradeReadError

from helpers import TOKEN, account, fixed_now, inventory_row, ready_config, response as sdk_response, unrealized_row


class Gateway:
    runtime_misconfigured = False

    def __init__(self):
        self.shutdown_calls = 0

    def shutdown(self):
        self.shutdown_calls += 1

    def runtime_misconfigured_for(self, _config):
        return self.runtime_misconfigured


class Portfolio:
    def __init__(self):
        self.calls = 0
        self.accept_unreconciled = []

    def read(self, accept_unreconciled=False):
        self.calls += 1
        self.accept_unreconciled.append(accept_unreconciled)
        return {
            "batchId": "batch",
            "queryDate": "2026-08-21",
            "accountFingerprint": "fingerprint",
            "emptyConfirmed": True,
            "positions": [],
            "reason": "EMPTY_CONFIRMED",
        }


class Quotes:
    def __init__(self):
        self.calls = 0

    async def read(self, codes, purpose):
        self.calls += 1
        assert purpose in {"LIVE", "INVENTORY"}
        return {"batchId": "batch", "quotes": [{"stockCode": codes[0], "status": "SUCCESS"}]}


class Trades:
    def __init__(self):
        self.calls = 0

    def read(self, start_date, end_date):
        self.calls += 1
        return {
            "batchId": "trade-batch",
            "startDate": start_date,
            "endDate": end_date,
            "accountFingerprint": "fingerprint",
            "emptyConfirmed": True,
            "trades": [],
        }


class EtfHoldings:
    def __init__(self):
        self.calls = 0

    async def read(self, codes):
        self.calls += 1
        return {
            "batchId": "etf-holdings-batch",
            "holdings": [
                {"stockCode": code, "status": "SUCCESS", "reason": None, "rawResponseJson": "{}"}
                for code in codes
            ],
        }


class ExplodingPortfolio:
    def read(self, accept_unreconciled=False):
        raise RuntimeError("TEST_PERSONAL_ID_SENTINEL TEST_API_KEY_SENTINEL")


class BankBalance:
    def __init__(self):
        self.calls = 0

    def read(self):
        self.calls += 1
        return {
            "queryDate": "2026-08-28",
            "observedAt": "2026-08-28T00:00:01Z",
            "accountFingerprint": "0123456789abcdef01234567",
            "currency": "TWD",
            "balance": "10000",
            "availableBalance": "9500",
        }


class Settlement:
    def __init__(self):
        self.calls = 0

    def read(self):
        self.calls += 1
        return {
            "details": [
                {
                    "date": "2026-08-27",
                    "settlementDate": "2026-08-29",
                    "buySettlement": "10020",
                    "sellSettlement": "1",
                    "currency": "TWD",
                }
            ]
        }


class RealizedGain:
    def __init__(self):
        self.calls = 0

    def read(self):
        self.calls += 1
        return {
            "rows": [
                {
                    "stockNo": "2330",
                    "buySell": "Sell",
                    "filledQty": 1000,
                    "filledPrice": "105.50",
                    "realizedProfit": "550.00",
                    "realizedLoss": "0",
                    "date": "2026-08-10",
                }
            ]
        }


def client_for(loader):
    gateway = Gateway()
    portfolio = Portfolio()
    quotes = Quotes()
    trades = Trades()
    etf_holdings = EtfHoldings()
    bank_balance = BankBalance()
    settlement = Settlement()
    realized_gain = RealizedGain()
    application = create_app(
        loader, gateway, portfolio, quotes, trades,
        etf_holdings_service=etf_holdings,
        bank_balance_service=bank_balance, settlement_service=settlement,
        realized_gain_service=realized_gain,
    )
    return (TestClient(application), gateway, portfolio, quotes, trades, etf_holdings,
            bank_balance, settlement, realized_gain)


def test_disabled_health_is_up_without_reading_sdk_or_secrets(tmp_path):
    client, gateway, portfolio, quotes, trades, etf_holdings, bank_balance, settlement, realized_gain = client_for(
        ConfigLoader(tmp_path, lambda: "false"))
    with client:
        response = client.get("/internal/health")
        assert response.status_code == 200
        assert set(response.json()) == {"status", "configState", "sdkVersion", "platform"}
        assert response.json()["status"] == "UP"
        assert response.json()["configState"] == "NOT_CONFIGURED"
        assert client.post("/internal/portfolio/read", json={"dryRun": True}).status_code == 503
        assert client.post("/internal/bank-balance/read").status_code == 503
        assert client.post("/internal/settlement/read").status_code == 503
        assert client.post("/internal/realized-gains/read").status_code == 503
    assert portfolio.calls == quotes.calls == trades.calls == etf_holdings.calls == bank_balance.calls == settlement.calls == 0
    assert realized_gain.calls == 0
    assert gateway.shutdown_calls == 1


def test_exact_adapter_routes_auth_and_methods(tmp_path):
    client, _gateway, portfolio, quotes, trades, etf_holdings, bank_balance, settlement, realized_gain = client_for(ready_config(tmp_path))
    headers = {"X-Internal-Service-Token": TOKEN}
    assert {(route.path, frozenset(route.methods or ())) for route in client.app.routes} == {
        ("/internal/health", frozenset({"GET"})),
        ("/internal/config", frozenset({"GET"})),
        ("/internal/portfolio/read", frozenset({"POST"})),
        ("/internal/orders/read", frozenset({"POST"})),
        ("/internal/market-data/tw-quotes", frozenset({"POST"})),
        ("/internal/market-data/etf-holdings", frozenset({"POST"})),
        ("/internal/trades/read", frozenset({"POST"})),
        ("/internal/market-data/taiex-index/stream", frozenset({"GET"})),
        ("/internal/bank-balance/read", frozenset({"POST"})),
        ("/internal/settlement/read", frozenset({"POST"})),
        ("/internal/realized-gains/read", frozenset({"POST"})),
        ("/internal/market-data/dividends/read", frozenset({"POST"})),
        ("/internal/market-data/technical-indicators/read", frozenset({"POST"})),
        ("/internal/market-data/intraday-technical-indicators/read", frozenset({"POST"})),
        ("/internal/market-data/stock-basic/read", frozenset({"POST"})),
        ("/internal/market-data/intraday-candles/read", frozenset({"POST"})),
        ("/internal/market-data/intraday-volumes/read", frozenset({"POST"})),
        ("/internal/market-data/historical-daily-candles/read", frozenset({"POST"})),
        ("/internal/market-data/historical-intraday-candles/read", frozenset({"POST"})),
        ("/internal/market-data/stock-push/subscriptions", frozenset({"POST"})),
        ("/internal/market-data/stock-push/stream", frozenset({"GET"})),
    }
    with client:
        assert client.get("/internal/health").status_code == 200
        assert client.get("/internal/config").status_code == 401
        assert client.get("/internal/config", headers={"X-Internal-Service-Token": "wrong"}).status_code == 403
        assert client.get(
            "/internal/config",
            headers=[("X-Internal-Service-Token", TOKEN), ("X-Internal-Service-Token", TOKEN)],
        ).status_code == 401
        assert client.get("/internal/config", headers=headers).status_code == 200
        assert client.post("/internal/portfolio/read", headers=headers, json={"dryRun": True}).status_code == 200
        assert client.post("/internal/market-data/tw-quotes", headers=headers, json={"codes": ["2330"], "purpose": "LIVE"}).status_code == 200
        assert client.post(
            "/internal/market-data/etf-holdings", headers=headers, json={"codes": ["0050"]}
        ).status_code == 200
        assert client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-21", "endDate": "2026-08-21"}
        ).status_code == 200
        assert client.post("/internal/trades/read", json={"startDate": "2026-08-21", "endDate": "2026-08-21"}).status_code == 401
        assert client.post("/internal/market-data/etf-holdings", json={"codes": ["0050"]}).status_code == 401
        assert client.post("/internal/bank-balance/read", headers=headers).status_code == 200
        assert client.post("/internal/bank-balance/read").status_code == 401
        assert client.post("/internal/settlement/read", headers=headers).status_code == 200
        assert client.post("/internal/settlement/read").status_code == 401
        assert client.post("/internal/realized-gains/read", headers=headers).status_code == 200
        assert client.post("/internal/realized-gains/read").status_code == 401
        assert client.get("/docs").status_code == 404
        assert client.get("/redoc").status_code == 404
        assert client.get("/openapi.json").status_code == 404
        assert client.get("/not-allowed").status_code == 404
        assert client.post("/internal/health").status_code == 405
        assert client.get("/internal/portfolio/read", headers=headers).status_code == 405
        assert client.get("/internal/trades/read", headers=headers).status_code == 405
        assert client.get("/internal/market-data/etf-holdings", headers=headers).status_code == 405
        assert client.get("/internal/bank-balance/read", headers=headers).status_code == 405
        assert client.get("/internal/settlement/read", headers=headers).status_code == 405
        assert client.get("/internal/realized-gains/read", headers=headers).status_code == 405
        assert client.get("/internal/market-data/taiex-index/stream", headers=headers).status_code == 503
    assert portfolio.calls == quotes.calls == 1
    assert trades.calls == 1
    assert etf_holdings.calls == 1
    assert bank_balance.calls == 1
    assert settlement.calls == 1
    assert realized_gain.calls == 1


def test_bank_balance_read_response_shape_and_reconcile_failure(tmp_path):
    headers = {"X-Internal-Service-Token": TOKEN}

    client, _gateway, _portfolio, _quotes, _trades, etf_holdings, bank_balance, _settlement, _realized_gain = client_for(ready_config(tmp_path))
    with client:
        response = client.post("/internal/bank-balance/read", headers=headers)
    assert response.status_code == 200
    assert response.json() == {
        "queryDate": "2026-08-28",
        "observedAt": "2026-08-28T00:00:01Z",
        "accountFingerprint": "0123456789abcdef01234567",
        "currency": "TWD",
        "balance": "10000",
        "availableBalance": "9500",
    }
    assert bank_balance.calls == 1

    class RejectingBankBalance:
        def read(self):
            raise BankBalanceError("RECONCILE_FAILED")

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                              bank_balance_service=RejectingBankBalance())
    with TestClient(application) as rejecting_client:
        rejected = rejecting_client.post("/internal/bank-balance/read", headers=headers)
    assert rejected.status_code == 503
    assert rejected.json() == {"detail": {"reason": "RECONCILE_FAILED"}}

    class FailingBankBalance:
        def read(self):
            raise SdkCallError("ACCOUNTING_TRANSPORT_FAILED")

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                              bank_balance_service=FailingBankBalance())
    with TestClient(application) as failing_client:
        failed = failing_client.post("/internal/bank-balance/read", headers=headers)
    assert failed.status_code == 503
    assert failed.json() == {"detail": {"reason": "ACCOUNTING_TRANSPORT_FAILED"}}


def test_settlement_read_response_shape_and_reconcile_failure(tmp_path):
    headers = {"X-Internal-Service-Token": TOKEN}

    client, _gateway, _portfolio, _quotes, _trades, etf_holdings, _bank_balance, settlement, _realized_gain = client_for(ready_config(tmp_path))
    with client:
        response = client.post("/internal/settlement/read", headers=headers)
    assert response.status_code == 200
    assert response.json() == {
        "details": [
            {
                "date": "2026-08-27",
                "settlementDate": "2026-08-29",
                "buySettlement": "10020",
                "sellSettlement": "1",
                "currency": "TWD",
            }
        ]
    }
    assert settlement.calls == 1

    class RejectingSettlement:
        def read(self):
            raise SettlementError("RECONCILE_FAILED")

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                              settlement_service=RejectingSettlement())
    with TestClient(application) as rejecting_client:
        rejected = rejecting_client.post("/internal/settlement/read", headers=headers)
    assert rejected.status_code == 503
    assert rejected.json() == {"detail": {"reason": "RECONCILE_FAILED"}}

    class FailingSettlement:
        def read(self):
            raise SdkCallError("ACCOUNTING_TRANSPORT_FAILED")

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                              settlement_service=FailingSettlement())
    with TestClient(application) as failing_client:
        failed = failing_client.post("/internal/settlement/read", headers=headers)
    assert failed.status_code == 503
    assert failed.json() == {"detail": {"reason": "ACCOUNTING_TRANSPORT_FAILED"}}


def test_realized_gains_read_response_shape_and_reconcile_failure(tmp_path):
    headers = {"X-Internal-Service-Token": TOKEN}

    client, _gateway, _portfolio, _quotes, _trades, etf_holdings, _bank_balance, _settlement, realized_gain = client_for(
        ready_config(tmp_path))
    with client:
        response = client.post("/internal/realized-gains/read", headers=headers)
    assert response.status_code == 200
    assert response.json() == {
        "rows": [
            {
                "stockNo": "2330",
                "buySell": "Sell",
                "filledQty": 1000,
                "filledPrice": "105.50",
                "realizedProfit": "550.00",
                "realizedLoss": "0",
                "date": "2026-08-10",
            }
        ]
    }
    assert realized_gain.calls == 1

    class RejectingRealizedGain:
        def read(self):
            raise RealizedGainError("RECONCILE_FAILED")

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                              realized_gain_service=RejectingRealizedGain())
    with TestClient(application) as rejecting_client:
        rejected = rejecting_client.post("/internal/realized-gains/read", headers=headers)
    assert rejected.status_code == 503
    assert rejected.json() == {"detail": {"reason": "RECONCILE_FAILED"}}

    class FailingRealizedGain:
        def read(self):
            raise SdkCallError("ACCOUNTING_TRANSPORT_FAILED")

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                              realized_gain_service=FailingRealizedGain())
    with TestClient(application) as failing_client:
        failed = failing_client.post("/internal/realized-gains/read", headers=headers)
    assert failed.status_code == 503
    assert failed.json() == {"detail": {"reason": "ACCOUNTING_TRANSPORT_FAILED"}}


def test_realized_gains_read_empty_rows_array_is_a_legal_200(tmp_path):
    headers = {"X-Internal-Service-Token": TOKEN}

    class EmptyRealizedGain:
        def __init__(self):
            self.calls = 0

        def read(self):
            self.calls += 1
            return {"rows": []}

    empty = EmptyRealizedGain()
    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                              realized_gain_service=empty)
    with TestClient(application) as client:
        response = client.post("/internal/realized-gains/read", headers=headers)
    assert response.status_code == 200
    assert response.json() == {"rows": []}
    assert empty.calls == 1


def test_settlement_read_empty_details_array_is_a_legal_200(tmp_path):
    headers = {"X-Internal-Service-Token": TOKEN}

    class EmptySettlement:
        def __init__(self):
            self.calls = 0

        def read(self):
            self.calls += 1
            return {"details": []}

    empty = EmptySettlement()
    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                              settlement_service=empty)
    with TestClient(application) as client:
        response = client.post("/internal/settlement/read", headers=headers)
    assert response.status_code == 200
    assert response.json() == {"details": []}
    assert empty.calls == 1


def test_portfolio_has_no_commit_mode_and_invalid_requests_are_400(tmp_path):
    client, _gateway, portfolio, _quotes, _trades, etf_holdings, _bank_balance, _settlement, _realized_gain = client_for(ready_config(tmp_path))
    headers = {"X-Internal-Service-Token": TOKEN}
    with client:
        assert client.post("/internal/portfolio/read", headers=headers, json={"dryRun": False}).status_code == 400
        assert client.post(
            "/internal/portfolio/read",
            headers=headers,
            json={"dryRun": True, "personalId": "forbidden"},
        ).status_code == 400
    assert portfolio.calls == 0


@pytest.mark.parametrize("value", ["true", 1, 0, None, []])
def test_portfolio_accept_unreconciled_must_be_a_json_boolean(tmp_path, value):
    client, _gateway, portfolio, *_rest = client_for(ready_config(tmp_path))
    with client:
        response = client.post(
            "/internal/portfolio/read",
            headers={"X-Internal-Service-Token": TOKEN},
            json={"dryRun": True, "acceptUnreconciled": value},
        )
    assert response.status_code == 400
    assert portfolio.calls == 0


def test_portfolio_accept_unreconciled_is_opt_in(tmp_path):
    client, _gateway, portfolio, *_rest = client_for(ready_config(tmp_path))
    headers = {"X-Internal-Service-Token": TOKEN}
    with client:
        for extra in ({}, {"acceptUnreconciled": False}, {"acceptUnreconciled": True}):
            assert client.post(
                "/internal/portfolio/read", headers=headers, json={"dryRun": True, **extra}
            ).status_code == 200
    assert portfolio.accept_unreconciled == [False, False, True]


def real_portfolio_client(tmp_path, inventories, unrealized):
    gateway = Gateway()
    gateway.read_accounting_pair = lambda: AccountingPair(
        sdk_response(inventories),
        sdk_response(unrealized),
        SelectedAccount(account(), "001", "00001234567"),
        TOKEN,
    )
    portfolio = PortfolioService(gateway, now=fixed_now)
    return TestClient(create_app(ready_config(tmp_path), gateway, portfolio, Quotes(), Trades()))


MISMATCHED_PAIR = (
    [inventory_row(), inventory_row(code="009826", board=21_777, odd=0)],
    [unrealized_row(), unrealized_row(code="009826", qty=18_666, cost="47.89")],
)


@pytest.mark.parametrize("extra", [{}, {"acceptUnreconciled": False}])
def test_portfolio_quantity_mismatch_stays_503_without_opt_in(tmp_path, extra):
    with real_portfolio_client(tmp_path, *MISMATCHED_PAIR) as client:
        response = client.post(
            "/internal/portfolio/read",
            headers={"X-Internal-Service-Token": TOKEN},
            json={"dryRun": True, **extra},
        )
    assert response.status_code == 503
    assert response.json() == {"detail": {"reason": "QUANTITY_MISMATCH"}}


def test_portfolio_opt_in_returns_held_codes_only_and_logs_no_sensitive_values(tmp_path, caplog):
    with caplog.at_level(logging.WARNING), real_portfolio_client(tmp_path, *MISMATCHED_PAIR) as client:
        response = client.post(
            "/internal/portfolio/read",
            headers={"X-Internal-Service-Token": TOKEN},
            json={"dryRun": True, "acceptUnreconciled": True},
        )
    assert response.status_code == 200
    body = response.json()
    assert body["positions"] == [{"stockCode": "2330", "shares": 3, "costPrice": "12.345"}]
    assert body["unreconciledCodes"] == ["009826"]
    assert body["emptyConfirmed"] is False
    for held_value in ("21777", "18666", "47.89"):
        assert held_value not in response.text

    messages = [r.getMessage() for r in caplog.records if r.name == "fubon_broker_service.app"]
    # Exact text: no shares, account, branch or cost can be present.
    assert messages == ["Fubon portfolio positions held reason=QUANTITY_MISMATCH codes=009826"]


def test_portfolio_opt_in_without_mismatch_returns_empty_list_and_no_warning(tmp_path, caplog):
    with caplog.at_level(logging.WARNING), real_portfolio_client(
        tmp_path, [inventory_row()], [unrealized_row()]
    ) as client:
        response = client.post(
            "/internal/portfolio/read",
            headers={"X-Internal-Service-Token": TOKEN},
            json={"dryRun": True, "acceptUnreconciled": True},
        )
    assert response.status_code == 200
    assert response.json()["unreconciledCodes"] == []
    assert not [r for r in caplog.records if r.name == "fubon_broker_service.app"]


def test_etf_holdings_request_body_validation_matrix(tmp_path):
    client, _gateway, _portfolio, _quotes, _trades, etf_holdings, _bank_balance, _settlement, _realized_gain = client_for(ready_config(tmp_path))
    headers = {"X-Internal-Service-Token": TOKEN}
    with client:
        assert client.post(
            "/internal/market-data/etf-holdings", headers=headers, json={"codes": []}
        ).status_code == 400
        assert client.post(
            "/internal/market-data/etf-holdings",
            headers=headers,
            json={"codes": [f"00{i:03d}" for i in range(100, 151)]},
        ).status_code == 400
        assert client.post(
            "/internal/market-data/etf-holdings",
            headers=headers,
            json={"codes": ["0050"], "purpose": "LIVE"},
        ).status_code == 400
        assert client.post(
            "/internal/market-data/etf-holdings", headers=headers, json={}
        ).status_code == 400
        response = client.post(
            "/internal/market-data/etf-holdings",
            headers=headers,
            json={"codes": [f"00{i:03d}" for i in range(100, 150)]},
        )
        assert response.status_code == 200
        assert len(response.json()["holdings"]) == 50
    assert etf_holdings.calls == 1


@pytest.mark.parametrize("body", [
    {"codes": ["0000"]}, {"codes": ["2330"]}, {"codes": ["AAPL"]},
    {"codes": ["0050", "0050"]}, {"codes": ["0050 "]}, {"codes": [" 0050"]},
    {"codes": ["00981a"]}, {"codes": ["00Ａ１"]}, {"codes": ["0050\n"]},
    {"codes": ["005"]}, {"codes": ["0012345"]}, {"codes": ["0050/secret"]},
    {"codes": [True]}, {"codes": [50]}, {"codes": [None]}, {"codes": "0050"},
    {"codes": ["0050"], "account": "ACCOUNT_SENTINEL"},
])
def test_etf_holdings_rejects_noncanonical_or_duplicate_codes_without_calling_service(tmp_path, body):
    client, _gateway, _portfolio, _quotes, _trades, etf_holdings, _bank_balance, _settlement, _realized_gain = client_for(ready_config(tmp_path))
    with client:
        response = client.post(
            "/internal/market-data/etf-holdings", headers={"X-Internal-Service-Token": TOKEN}, json=body,
        )
    assert response.status_code == 400
    assert response.json() == {"reason": "INVALID_REQUEST"}
    assert etf_holdings.calls == 0


def test_etf_holdings_accepts_numeric_and_active_etf_symbols_and_checks_each_auth_form(tmp_path):
    client, _gateway, _portfolio, _quotes, _trades, etf_holdings, _bank_balance, _settlement, _realized_gain = client_for(ready_config(tmp_path))
    body = {"codes": ["0050", "006208", "00981A", "00631L"]}
    with client:
        assert client.post("/internal/market-data/etf-holdings", json=body).status_code == 401
        assert client.post(
            "/internal/market-data/etf-holdings", json=body,
            headers={"X-Internal-Service-Token": "wrong"},
        ).status_code == 403
        assert client.post(
            "/internal/market-data/etf-holdings", json=body,
            headers=[("X-Internal-Service-Token", TOKEN), ("X-Internal-Service-Token", TOKEN)],
        ).status_code == 401
        response = client.post(
            "/internal/market-data/etf-holdings", json=body, headers={"X-Internal-Service-Token": TOKEN},
        )
    assert response.status_code == 200
    assert [row["stockCode"] for row in response.json()["holdings"]] == body["codes"]
    assert response.json()["counters"]["SUCCESS"] == 1
    assert response.json()["counters"]["QUOTE_FAILED"] == 0
    assert etf_holdings.calls == 1


def test_etf_holdings_returns_503_when_disabled_or_misconfigured(tmp_path):
    client, _gateway, _portfolio, _quotes, _trades, etf_holdings, _bank_balance, _settlement, _realized_gain = client_for(
        ConfigLoader(tmp_path, lambda: "false")
    )
    with client:
        assert client.post(
            "/internal/market-data/etf-holdings", json={"codes": ["0050"]}
        ).status_code == 503

    loader = ready_config(tmp_path)
    (tmp_path / "shared" / "internal-service-token").unlink()
    client, _gateway, _portfolio, _quotes, _trades, etf_holdings, _bank_balance, _settlement, _realized_gain = client_for(loader)
    headers = {"X-Internal-Service-Token": TOKEN}
    with client:
        assert client.post(
            "/internal/market-data/etf-holdings", headers=headers, json={"codes": ["0050"]}
        ).status_code == 503
    assert etf_holdings.calls == 0


def test_etf_route_returns_only_normalized_fields_and_counts_mixed_batch_failure(tmp_path):
    class ProviderGateway(Gateway):
        def read_etf_holdings(self, code):
            if code == "0056":
                raise RuntimeError("SECRET_SENTINEL")
            return {
                "symbol": code, "account": "ACCOUNT_SENTINEL", "api-key": "SECRET_SENTINEL",
                "data": [{"date": "2026-08-20", "components": [
                    {"symbol": "2330", "name": "台積電", "weight": 58.82, "quantity": 530358242},
                ]}],
            }

    gateway = ProviderGateway()
    application = create_app(
        ready_config(tmp_path), gateway,
        etf_holdings_service=EtfHoldingsService(gateway, now=fixed_now),
    )
    with TestClient(application) as client:
        response = client.post(
            "/internal/market-data/etf-holdings", json={"codes": ["0050", "0056"]},
            headers={"X-Internal-Service-Token": TOKEN},
        )
    assert response.status_code == 200
    body = response.json()
    assert "SENTINEL" not in response.text
    assert set(body) == {"batchId", "holdings", "counters"}
    assert json.loads(body["holdings"][0]["rawResponseJson"]) == {
        "schemaVersion": 1, "stockCode": "0050", "sourceDate": "2026-08-20",
        "holdings": [{"stockCode": "2330", "stockName": "台積電", "weight": "58.82", "shares": "530358242"}],
    }
    assert body["holdings"][1] == {
        "stockCode": "0056", "status": "FAILURE", "reason": "ETF_HOLDINGS_FAILED", "rawResponseJson": None,
    }
    assert body["counters"]["QUOTE_FAILED"] == 1
    assert body["counters"]["SUCCESS"] == 0


def test_trades_read_rejects_malformed_dates_and_oversized_ranges(tmp_path):
    client, _gateway, _portfolio, _quotes, trades, etf_holdings, _bank_balance, _settlement, _realized_gain = client_for(ready_config(tmp_path))
    headers = {"X-Internal-Service-Token": TOKEN}
    with client:
        assert client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "not-a-date", "endDate": "2026-08-21"}
        ).status_code == 400
        assert client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-21", "endDate": "2026/08/21"}
        ).status_code == 400
        assert client.post(
            "/internal/trades/read",
            headers=headers,
            json={"startDate": "2026-08-21", "endDate": "2026-08-21", "dryRun": True},
        ).status_code == 400
        response = client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-22", "endDate": "2026-08-21"}
        )
        assert response.status_code == 400
        assert response.json()["detail"]["reason"] == "INVALID_DATE_RANGE"
        response = client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-01", "endDate": "2026-08-09"}
        )
        assert response.status_code == 400
        assert response.json()["detail"]["reason"] == "INVALID_DATE_RANGE"
        # exactly 7 days apart is within bounds
        assert client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-01", "endDate": "2026-08-08"}
        ).status_code == 200
    assert trades.calls == 1


def test_trades_read_maps_reconciliation_failure_to_sanitized_503(tmp_path):
    class RejectingTrades:
        def read(self, start_date, end_date):
            raise TradeReadError("RECONCILE_FAILED")

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), RejectingTrades())
    headers = {"X-Internal-Service-Token": TOKEN}
    with TestClient(application) as client:
        response = client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-21", "endDate": "2026-08-21"}
        )
    assert response.status_code == 503
    assert response.json() == {"detail": {"reason": "RECONCILE_FAILED"}}


def test_trades_read_maps_sdk_call_error_to_sanitized_503(tmp_path):
    class FailingTrades:
        def read(self, start_date, end_date):
            raise SdkCallError("FILLED_HISTORY_UNAVAILABLE", misconfigured=True)

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), FailingTrades())
    headers = {"X-Internal-Service-Token": TOKEN}
    with TestClient(application) as client:
        response = client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-21", "endDate": "2026-08-21"}
        )
    assert response.status_code == 503
    assert response.json() == {"detail": {"reason": "FILLED_HISTORY_UNAVAILABLE"}}


def test_trades_read_vendor_detail_never_reaches_sanitized_503_body(tmp_path):
    class RejectingTradesWithVendorDetail:
        def read(self, start_date, end_date):
            raise TradeReadError("FILLED_HISTORY_FAILED", detail="帳號未開通此查詢")

    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), RejectingTradesWithVendorDetail())
    headers = {"X-Internal-Service-Token": TOKEN}
    with TestClient(application) as client:
        response = client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-21", "endDate": "2026-08-21"}
        )
    assert response.status_code == 503
    assert response.json() == {"detail": {"reason": "FILLED_HISTORY_FAILED"}}
    assert "帳號未開通此查詢" not in response.text


def test_enabled_missing_shared_token_is_healthy_but_functionally_misconfigured(tmp_path):
    loader = ready_config(tmp_path)
    (tmp_path / "shared" / "internal-service-token").unlink()
    client, _gateway, portfolio, quotes, trades, etf_holdings, bank_balance, settlement, realized_gain = client_for(loader)
    with client:
        health = client.get("/internal/health")
        assert health.status_code == 200
        assert health.json()["configState"] == "MISCONFIGURED"
        assert client.get("/internal/config").status_code == 503
        assert client.post("/internal/portfolio/read", json={"dryRun": True}).status_code == 503
        assert client.post("/internal/bank-balance/read").status_code == 503
        assert client.post("/internal/settlement/read").status_code == 503
        assert client.post("/internal/realized-gains/read").status_code == 503
    assert portfolio.calls == quotes.calls == trades.calls == etf_holdings.calls == bank_balance.calls == settlement.calls == 0
    assert realized_gain.calls == 0


def test_invalid_enabled_flag_is_misconfigured_not_disabled(tmp_path):
    client, _gateway, portfolio, quotes, trades, etf_holdings, bank_balance, settlement, realized_gain = client_for(
        ConfigLoader(tmp_path, lambda: "not-a-boolean"))
    with client:
        health = client.get("/internal/health")
        functional = client.get("/internal/config")
    assert health.json()["configState"] == "MISCONFIGURED"
    assert functional.status_code == 503
    assert functional.json() == {"detail": {"reason": "INVALID_ENABLED_FLAG"}}
    assert portfolio.calls == quotes.calls == trades.calls == etf_holdings.calls == bank_balance.calls == settlement.calls == 0
    assert realized_gain.calls == 0


def test_runtime_misconfiguration_returns_503_without_retrying_functionality(tmp_path):
    client, gateway, portfolio, quotes, trades, etf_holdings, bank_balance, settlement, realized_gain = client_for(ready_config(tmp_path))
    gateway.runtime_misconfigured = True
    headers = {"X-Internal-Service-Token": TOKEN}
    with client:
        assert client.get("/internal/health").json()["configState"] == "MISCONFIGURED"
        assert client.get("/internal/config", headers=headers).status_code == 503
        assert client.post("/internal/portfolio/read", headers=headers, json={"dryRun": True}).status_code == 503
        assert client.post(
            "/internal/market-data/tw-quotes", headers=headers, json={"codes": ["2330"], "purpose": "LIVE"}
        ).status_code == 503
        assert client.post(
            "/internal/market-data/etf-holdings", headers=headers, json={"codes": ["0050"]}
        ).status_code == 503
        assert client.post(
            "/internal/trades/read", headers=headers, json={"startDate": "2026-08-21", "endDate": "2026-08-21"}
        ).status_code == 503
        assert client.post("/internal/bank-balance/read", headers=headers).status_code == 503
        assert client.post("/internal/settlement/read", headers=headers).status_code == 503
        assert client.post("/internal/realized-gains/read", headers=headers).status_code == 503
    assert portfolio.calls == quotes.calls == trades.calls == etf_holdings.calls == bank_balance.calls == settlement.calls == 0
    assert realized_gain.calls == 0


def test_unexpected_exception_is_sanitized_before_response_and_log(tmp_path, caplog):
    gateway = Gateway()
    application = create_app(ready_config(tmp_path), gateway, ExplodingPortfolio(), Quotes(), Trades())
    headers = {"X-Internal-Service-Token": TOKEN}
    with TestClient(application) as client:
        response = client.post("/internal/portfolio/read", headers=headers, json={"dryRun": True})
    assert response.status_code == 503
    assert response.json() == {"reason": "INTERNAL_FAILURE"}
    assert "TEST_PERSONAL_ID_SENTINEL" not in caplog.text
    assert "TEST_API_KEY_SENTINEL" not in caplog.text
    assert "reason=INTERNAL_FAILURE" in caplog.text


def test_redactor_removes_registered_values_and_sensitive_labels():
    source = (
        "personal-id=TEST_PERSONAL_ID_SENTINEL account=TEST_ACCOUNT_SENTINEL "
        "branch_no=001 api-key=TEST_API_KEY_SENTINEL "
        "certificate-password=TEST_CERT_PASSWORD_SENTINEL cert_path=/private/certificate.pfx"
    )
    output = redact(source, ["TEST_PERSONAL_ID_SENTINEL", "TEST_ACCOUNT_SENTINEL"])
    assert "TEST_PERSONAL_ID_SENTINEL" not in output
    assert "TEST_ACCOUNT_SENTINEL" not in output
    assert "TEST_API_KEY_SENTINEL" not in output
    assert "TEST_CERT_PASSWORD_SENTINEL" not in output
    assert "001" not in output
    assert "/private/certificate.pfx" not in output


def test_log_pipeline_redacts_a_careless_raw_value_not_just_the_redact_function(caplog):
    """Proves the redactor is actually wired into the logging output pipeline.

    Every real call site in this service only ever logs a fixed reason code
    (e.g. "reason=SDK_LOGIN_FAILED"), so calling redact() in isolation (as
    test_redactor_removes_registered_values_and_sensitive_labels does) cannot
    tell us whether a *careless future call site* would actually be caught.
    Here we bypass that convention deliberately: log straight through the
    exact logger objects app.py installs the central filter on, using a
    message that embeds a raw personal-id/account/api-key value the way an
    accidental `logger.warning(f"... {exc}")` might. If the filter is truly
    on the output path, the raw values never reach the emitted record.
    """
    app_module.install_log_redaction(
        logging.getLogger("fubon_broker_service.app"),
        logging.getLogger("fubon_broker_service.sdk_gateway"),
    )
    app_logger = logging.getLogger("fubon_broker_service.app")
    sdk_logger = logging.getLogger("fubon_broker_service.sdk_gateway")

    with caplog.at_level(logging.WARNING):
        app_logger.warning(
            "unexpected raw leak personal-id=%s account=%s",
            "A123456789",
            "00099998888",
        )
        sdk_logger.error("sdk raw response leaked api-key=%s", "TEST_RAW_APIKEY_LEAK_SENTINEL")

    assert "A123456789" not in caplog.text
    assert "00099998888" not in caplog.text
    assert "TEST_RAW_APIKEY_LEAK_SENTINEL" not in caplog.text
    assert caplog.text.count("[REDACTED]") >= 3


def test_redact_mapping_preserves_response_schema_while_redacting_string_leaves():
    payload = {
        "reason": "SDK_LOGIN_FAILED",
        "detail": {"debug": "account=00099998888 unexpected"},
        "positions": [{"stockCode": "2330", "shares": 3}],
        "counters": {"SUCCESS": 1},
        "emptyConfirmed": False,
        "note": None,
    }
    result = redact_mapping(payload)
    assert result["reason"] == "SDK_LOGIN_FAILED"
    assert "00099998888" not in result["detail"]["debug"]
    assert "[REDACTED]" in result["detail"]["debug"]
    assert result["positions"] == [{"stockCode": "2330", "shares": 3}]
    assert result["counters"] == {"SUCCESS": 1}
    assert result["emptyConfirmed"] is False
    assert result["note"] is None
    assert set(result) == set(payload)


def test_selector_must_be_absent_or_a_complete_pair(tmp_path):
    loader = ready_config(tmp_path, branch="001")
    snapshot = loader.load()
    assert snapshot.state == "MISCONFIGURED"
    assert snapshot.reason == "INCOMPLETE_ACCOUNT_SELECTOR"
    assert "TEST_PERSONAL_ID_SENTINEL" not in repr(snapshot)


def test_etf_failure_does_not_change_the_exact_thirteen_counter_keys_seen_by_other_routes(tmp_path):
    expected_keys = {
        "DISABLED", "MISCONFIGURED", "CALENDAR_UNKNOWN", "ACCOUNTING_FAILED", "RECONCILE_FAILED",
        "QUOTE_FAILED", "NO_OWNER", "NO_TODAY_SNAPSHOT", "BROKER_MISSING", "DRY_RUN", "SUCCESS",
        "EMPTY_CLEARED", "ROLLED_BACK",
    }
    client, _gateway, _portfolio, _quotes, _trades, etf, _bank_balance, _settlement, _realized_gain = client_for(ready_config(tmp_path))

    async def mixed_result(codes):
        return {"batchId": "etf-batch", "holdings": [
            {"stockCode": codes[0], "status": "SUCCESS", "reason": None, "rawResponseJson": "{}"},
            {"stockCode": codes[1], "status": "FAILURE", "reason": "ETF_HOLDINGS_FAILED", "rawResponseJson": None},
        ]}

    etf.read = mixed_result
    headers = {"X-Internal-Service-Token": TOKEN}
    with client:
        before = client.post("/internal/market-data/tw-quotes", headers=headers,
                             json={"codes": ["2330"], "purpose": "LIVE"})
        holdings = client.post("/internal/market-data/etf-holdings", headers=headers,
                               json={"codes": ["0050", "0056"]})
        after = client.post("/internal/market-data/tw-quotes", headers=headers,
                            json={"codes": ["2330"], "purpose": "LIVE"})
        portfolio = client.post("/internal/portfolio/read", headers=headers, json={"dryRun": True})
    for response in (before, holdings, after, portfolio):
        assert response.status_code == 200
        assert set(response.json()["counters"]) == expected_keys
        assert "ETF_HOLDINGS_FAILED" not in response.json()["counters"]
    assert before.json()["counters"]["QUOTE_FAILED"] == 0
    for response in (holdings, after, portfolio):
        assert response.json()["counters"]["QUOTE_FAILED"] == 1
    assert holdings.json()["holdings"][1]["reason"] == "ETF_HOLDINGS_FAILED"


def test_settlement_route_preserves_explicit_unknown_direction_taxes(tmp_path):
    from accounting_fixtures import NOW, AccountingGateway, settlement_data, settlement_row
    from fubon_broker_service.settlement import SettlementService

    raw = settlement_row(buy_tax=None, sell_tax=None)
    service = SettlementService(AccountingGateway(settlement_data([raw])), now=lambda: NOW)
    application = create_app(ready_config(tmp_path), Gateway(), Portfolio(), Quotes(), Trades(),
                             settlement_service=service)
    with TestClient(application) as client:
        response = client.post("/internal/settlement/read", headers={"X-Internal-Service-Token": TOKEN})
    assert response.status_code == 200
    row = response.json()["details"][0]
    assert "buyTax" in row and row["buyTax"] is None
    assert "sellTax" in row and row["sellTax"] is None
    assert row["buySettlement"] == "-1002"
