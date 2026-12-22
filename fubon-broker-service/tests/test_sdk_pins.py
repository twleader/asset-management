"""Offline supply-chain pins and the query-only boundary for the official broker SDK."""
from __future__ import annotations

import ast
import importlib.metadata
from pathlib import Path
import re
from urllib.parse import urlsplit

import pytest

from fubon_broker_service import app


SOURCE = Path(app.__file__).parent
ROOT = Path(__file__).resolve().parents[1]
FORBIDDEN_SDK_METHODS = frozenset("""
    place_order cancel_order modify_price modify_quantity make_modify_price_obj make_modify_quantity_obj
    modify_lot make_modify_lot_obj batch_place_order batch_cancel_order batch_modify_price
    batch_modify_quantity batch_modify_lot single_condition multi_condition single_condition_stop
    multi_condition_stop single_condition_day_trade multi_condition_day_trade time_slice_order trail_profit
    cancel_condition_orders reserve_cash reserve_stock transfer_stock
""".split())


def dockerfile():
    return (ROOT / "Dockerfile").read_text()


def docker_arg(name):
    values = re.findall(rf"^ARG {name}=(\S+)$", dockerfile(), re.MULTILINE)
    assert len(values) == 1, name
    return values[0]


def forbidden_methods(tree):
    found = set()
    for node in ast.walk(tree):
        # Covers Name.id, Attribute.attr, def/alias names, aliases, arguments and keywords alike.
        for field in ("id", "attr", "name", "asname", "arg", "module"):
            value = getattr(node, field, None)
            if isinstance(value, str):
                found.update(value.split("."))
        if isinstance(node, ast.Constant) and isinstance(node.value, str):
            found.add(node.value)
    return found & FORBIDDEN_SDK_METHODS


def test_sdk_version_is_identical_in_url_wheel_check_and_reported_fallback(monkeypatch):
    def missing(name):
        raise importlib.metadata.PackageNotFoundError(name)
    monkeypatch.setattr(importlib.metadata, "version", missing)
    url = urlsplit(docker_arg("FUBON_SDK_URL"))
    assert (url.scheme, url.netloc) == ("https", "www.fbs.com.tw")
    archive = re.fullmatch(r"fubon_neo-([^-]+)-cp37-abi3-manylinux\w*_x86_64\.manylinux\w*_x86_64\.zip",
                           url.path.rsplit("/", 1)[-1])
    assert archive is not None
    wheels = re.findall(r"-name 'fubon_neo-([^-]+)-\*\.whl'", dockerfile())
    assert wheels == [archive[1]] == [app._sdk_version()]


def test_sdk_archive_and_wheel_have_distinct_strictly_verified_hashes():
    names = ("FUBON_SDK_ZIP_SHA256", "FUBON_SDK_WHEEL_SHA256")
    hashes = [docker_arg(name) for name in names]
    assert all(re.fullmatch(r"[0-9a-f]{64}", value) for value in hashes)
    assert hashes[0] != hashes[1]
    for name in names:
        assert re.search(rf'"\${name}" \S+ \| sha256sum --check --strict;', dockerfile()), name
    assert re.search(r"/pip check;", dockerfile())


def test_market_data_dependency_is_exactly_pinned_within_sdk_declared_range():
    pins = re.findall(r"^fugle-marketdata.*$", (ROOT / "requirements.txt").read_text(), re.MULTILINE)
    # SDK 2.5.0 declares >=2.8.0rc1,<2.9.
    assert len(pins) == 1 and re.fullmatch(r"fugle-marketdata==2\.8\.(\d+|0rc[1-9]\d*)", pins[0])


def test_source_never_names_a_state_changing_sdk_method():
    paths = sorted(SOURCE.rglob("*.py"))
    assert paths
    assert {path.name: hits for path in paths if (hits := forbidden_methods(ast.parse(path.read_text())))} == {}


@pytest.mark.parametrize("code", [
    "sdk.stock.place_order(account, order)",
    "getattr(sdk.stock, 'place_order')",
    "from vendor import place_order as harmless",
    "from vendor import harmless as place_order",
    "import vendor.place_order",
])
def test_scanner_detects_attribute_string_and_import_forms(code):
    assert forbidden_methods(ast.parse(code)) == {"place_order"}
