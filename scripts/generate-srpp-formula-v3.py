#!/usr/bin/env python3
"""Replay D218 formula identity from exact implementation bytes; never touches V1/V2."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
VERSION = "ASSET_MGMT_SRPP_V3"
CALCULATION_ID = "DIVIDEND_TOPUP_D218_COMPLETED_TWO_SESSIONS_FIXED_WAVE_CUMULATIVE_BUDGET"
SESSION_TIMES_PATH = "src/main/java/com/steven/assets/service/srpp/us/UsSessionTimes.java"
SESSION_TIMES_SOURCE = "backend/" + SESSION_TIMES_PATH
SESSION_TIMES_MIRROR = "external-materials-service/" + SESSION_TIMES_PATH
ASSET_JAVA_SOURCES = (
    "backend/src/main/java/com/steven/assets/service/PriceQueryService.java",
    "backend/src/main/java/com/steven/assets/service/StockPriceService.java",
    "backend/src/main/java/com/steven/assets/service/UsCompletedAssetValuation.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsReportCalendar.java",
    SESSION_TIMES_SOURCE,
    "backend/src/main/java/com/steven/assets/service/LatestAssetsSnapshotService.java",
    "backend/src/main/java/com/steven/assets/service/LatestAssetsService.java",
)
JAVA_SOURCES = (
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppDividendStabilization.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportTopupSizing.java",
    "backend/src/main/java/com/steven/assets/service/srpp/decision/D238Subaccounts.java",
    "backend/src/main/java/com/steven/assets/service/srpp/decision/DailyDecisionCalculator.java",
    "backend/src/main/java/com/steven/assets/service/srpp/decision/DecisionInputCaptureAdapter.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportFubonOverlay.java",
)
ZERO_TARGET_JAVA_SOURCES = (
    "backend/src/main/java/com/steven/assets/repository/SrppReportRepository.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppStrategyAccountCapture.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppStrategyAccountRules.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppZeroTargetExitContext.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppZeroTargetHighZoneExitCalculator.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppZeroTargetPortfolioFloor.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppZeroTargetProtection.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppNamedRadarSellCalculator.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportExtraCaptureAdapter.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsReportPublisher.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsReportCalendar.java",
    SESSION_TIMES_SOURCE,
    SESSION_TIMES_MIRROR,
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsReportCaptureAdapter.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsCoreSellCalculator.java",
    # Task 664 adds completed US price evidence to D-236. The existing D-222 source list
    # already binds ClosePersister, DistributionAdjustedPriceService and both radar services.
    "backend/src/main/java/com/steven/assets/model/marketdata/UsPriceBasisReceipt.java",
    "backend/src/main/java/com/steven/assets/repository/JdbcUsCompletedPriceBasisRepository.java",
    "backend/src/main/java/com/steven/assets/service/port/UsCompletedPriceBasisReadPort.java",
    "backend/src/main/java/com/steven/assets/service/UsCompletedPriceBasis.java",
    "backend/src/main/java/com/steven/assets/service/UsCurrentSessionDividendEvidence.java",
    "backend/src/main/java/com/steven/assets/service/SrppCompletedTechnicalService.java",
    "backend/src/main/java/com/steven/assets/service/TechnicalIndicatorService.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/model/marketdata/UsPriceBasisData.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/UsPriceBasisEvidencePort.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/UsPriceBasisSourcePort.java",
    # Tasks 681 and 698: bind the live US quote sources, the completed-price client and their shared transport.
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/client/PriceFetchClient.java",
    # Task 703: types and ports moved out of the bound price client and its consumers.
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/model/marketdata/PriceBarData.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/ClosingPriceSourcePort.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/HistoricalPriceSourcePort.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/IntradayBarSourcePort.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/KrPriceSourcePort.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/TwSessionReferenceSourcePort.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/client/UsLiveQuoteFetcher.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/client/UsNasdaqTransport.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/client/UsPriceBasisSources.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/HistoricalBackfillService.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/CommodityPriceSourcePort.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/ExchangeRateHistorySourcePort.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/UsCanonicalCashVerifier.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/UsPriceBasisEvidenceStore.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/PricePoller.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/UsPriceBasisProducer.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/UsPriceBasisProof.java",
    # Task 670: the background day calendar supplies the current-session radar gate.
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/UsDividendDaySource.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/client/NasdaqDividendCalendarClient.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/DividendPersister.java",
    "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/DividendSourcePort.java",
    "backend/src/main/java/com/steven/assets/srpp/SrppReserveAllocation.java",
    "bff/src/main/java/com/steven/assets/bff/publicsrpp/SrppZeroTargetExitValidator.java",
    "bff/src/main/java/com/steven/assets/bff/publicsrpp/SrppCompletionReserveAllocation.java",
)
ZERO_TARGET_PYTHON_SOURCES = ("scripts/zero_target_high_zone_exit.py", "scripts/correction_dip.py",
                              "scripts/execution_policy.py", "scripts/reserve_allocation.py")
CATHAY_PLANNING_JAVA_SOURCES = (
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportReservationCapture.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsReportPublisher.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/CathayUsFundingPlanning.java",
    "backend/src/main/java/com/steven/assets/service/srpp/report/SrppPooledFunding.java",
    # D-186 checks verified settlement funding and fees for the individual US order.
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsTacticalCalculator.java",
    # Task 677: sources frozen before publication, including private-ledger evidence and its fingerprint.
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsTacticalAccountPort.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsTacticalAccountCapture.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsTacticalEvidenceCapture.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsTacticalMarketFacts.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsTacticalPlanEvidence.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsTacticalPrivateEvidence.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsReportFingerprint.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsReportCaptureAdapter.java",
    "backend/src/main/java/com/steven/assets/service/srpp/us/UsReportEnvelopeValidator.java",
    "bff/src/main/java/com/steven/assets/bff/publicsrpp/SrppUsReportResponseValidator.java",
)
CATHAY_PLANNING_PYTHON_SOURCE = "scripts/cathay_us_funding_planning.py"
PYTHON_SOURCE = "scripts/dividend_stabilization.py"
FIXTURE = ROOT / "spec/fixtures/srpp_formula_manifest_v3.json"
CATALOG = ROOT / "backend/src/main/java/com/steven/assets/srpp/SrppFormulaCatalog.java"
BFF_MIRROR = ROOT / "bff/src/main/resources/srpp/formula_manifest_v3.json"
MARKER = re.compile(r"(?<=    // BEGIN GENERATED D218 FORMULA V3\n).*?(?=    // END GENERATED D218 FORMULA V3)", re.S)
V2_DIGEST = "0f3d9b67dcb7d519f8ef5e9ee378d86eaf26228409199bc487036732e0186e86"


def canonical(value: object) -> str:
    # This manifest has ASCII keys, strings only, and no floating point values.
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def expected(srpp_root: Path) -> str:
    legacy = json.loads((ROOT / "spec/fixtures/srpp_formula_manifest_v2.json").read_bytes())
    if hashlib.sha256(canonical(legacy).encode()).hexdigest() != V2_DIGEST:
        raise ValueError("HISTORICAL_V2_MANIFEST_CHANGED")
    legacy["schema"] = "SRPP_FORMULA_MANIFEST_V3"
    legacy["formulaVersion"] = VERSION
    legacy["calculations"]["assets"]["sourceSha256"] = {
        "asset-management/" + p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest()
        for p in ASSET_JAVA_SOURCES
    }
    hashes = {"asset-management/" + p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest()
              for p in JAVA_SOURCES}
    hashes["SRPP/" + PYTHON_SOURCE] = hashlib.sha256((srpp_root / PYTHON_SOURCE).read_bytes()).hexdigest()
    legacy["calculations"]["dividendStabilization"] = {
        "calculationId": CALCULATION_ID, "sourceSha256": hashes}
    reserve_java = (
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/UsCompletedEvidenceRetry.java",
        "backend/src/main/java/com/steven/assets/srpp/SrppReserveAllocation.java",
        "backend/src/main/java/com/steven/assets/srpp/SrppPolicyDocument.java",
        "backend/src/main/java/com/steven/assets/srpp/SrppModuleCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportShortUsCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportStateCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/us/UsCoreSellCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportMediumDipCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportExtraCaptureAdapter.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppTwBearHistory.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportProducerScheduler.java",
        "backend/src/main/java/com/steven/assets/repository/AssetTransactionRepository.java",
        "backend/src/main/java/com/steven/assets/service/DistributionAdjustedPriceService.java",
        "backend/src/main/java/com/steven/assets/service/RadarCompletedPriceDrawdown.java",
        "backend/src/main/java/com/steven/assets/service/RadarInputAssembler.java",
        "backend/src/main/java/com/steven/assets/service/TradingRadarService.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/VooCompletedEvidence.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/VooCompletedEvidenceRepository.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/VooCompletedEvidenceReader.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/model/marketdata/VooCompletedSourceWindow.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/VooCompletedSourcePort.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/client/VooCompletedEvidenceSources.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/ClosePersister.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/ClosingPriceSourcePort.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/TwOfficialCloseSourcePort.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/VooCompletedEvidenceProducer.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/VooCompletedEvidenceProof.java",
        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/VooCompletedEvidenceStore.java",
    )
    reserve_hashes = {"asset-management/" + p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest() for p in reserve_java}
    for source in ("scripts/reserve_allocation.py", "scripts/tw_bear_ledger.py"):
        reserve_hashes["SRPP/" + source] = hashlib.sha256((srpp_root / source).read_bytes()).hexdigest()
    legacy["calculations"]["reserveAllocation"] = {"calculationId": "REAL_TWD_RESERVE_ALLOCATION_D222", "sourceSha256": reserve_hashes}
    named_java = (
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppStrategyAccountCapture.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppStrategyAccountRules.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportMediumDipCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportExtraCaptureAdapter.java",
        "backend/src/main/java/com/steven/assets/srpp/SrppNamedCashRotation.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppNamedRadarSellCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppNamedCashBuyBudget.java",
    )
    named_hashes = {"asset-management/" + p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest() for p in named_java}
    named_hashes["SRPP/scripts/named_cash_rotation.py"] = hashlib.sha256((srpp_root / "scripts/named_cash_rotation.py").read_bytes()).hexdigest()
    named_hashes["SRPP/scripts/execution_policy.py"] = hashlib.sha256((srpp_root / "scripts/execution_policy.py").read_bytes()).hexdigest()
    legacy["calculations"]["namedCashRotation"] = {"calculationId": "NAMED_CASH_ROTATION_D223", "sourceSha256": named_hashes}
    # Task 623: D-143 009826 lots and D-234 VT shares; VERSION and formulaVersion stay unchanged.
    satellite_java = (
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppSatelliteBuildCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppSatelliteBuildPolicy.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppSatelliteBuildCapture.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportExtraCaptureAdapter.java",
        # The final D-175 price check and 009826 quote-gap recovery run in the projection.
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppOrderPlanV2.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportProducerScheduler.java",
    )
    satellite_hashes = {"asset-management/" + p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest() for p in satellite_java}
    satellite_hashes["SRPP/scripts/execution_policy.py"] = hashlib.sha256((srpp_root / "scripts/execution_policy.py").read_bytes()).hexdigest()
    legacy["calculations"]["satelliteBuild"] = {"calculationId": "GLOBAL_EQUITY_SATELLITE_BUILD_D143_D234", "sourceSha256": satellite_hashes}
    # Task 638: generic TW/US zero-target exit; every financial dependency is byte-bound.
    zero_hashes = {"asset-management/" + p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest() for p in ZERO_TARGET_JAVA_SOURCES}
    for source in ZERO_TARGET_PYTHON_SOURCES:
        zero_hashes["SRPP/" + source] = hashlib.sha256((srpp_root / source).read_bytes()).hexdigest()
    legacy["calculations"]["zeroTargetHighZoneExit"] = {
        "calculationId": "ZERO_TARGET_HIGH_ZONE_EXIT_D236", "sourceSha256": zero_hashes}
    watch_java = (
        "backend/src/main/java/com/steven/assets/repository/SrppReportRepository.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/FileSrppReportConsumerState.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportConsumerStatePort.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportProducerScheduler.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportPublisher.java",
        "backend/src/main/java/com/steven/assets/service/srpp/report/UnavailableSrppReportConsumerState.java",
    )
    watch_python = ("scripts/core_sell_guard.py", "scripts/tw_core_watch_projection.py",
                    "scripts/seed_tw_core_watch_projection.py")
    watch_hashes = {"asset-management/" + path: hashlib.sha256((ROOT / path).read_bytes()).hexdigest()
                    for path in watch_java}
    watch_hashes.update({"SRPP/" + path: hashlib.sha256((srpp_root / path).read_bytes()).hexdigest()
                         for path in watch_python})
    legacy["calculations"]["taiwanCoreWatch"] = {
        "calculationId": "TW_CORE_WATCH_D174_VERIFIED_READ_PROJECTION", "sourceSha256": watch_hashes}
    planning_hashes = {"asset-management/" + path: hashlib.sha256((ROOT / path).read_bytes()).hexdigest()
                       for path in CATHAY_PLANNING_JAVA_SOURCES}
    planning_hashes["SRPP/" + CATHAY_PLANNING_PYTHON_SOURCE] = hashlib.sha256(
        (srpp_root / CATHAY_PLANNING_PYTHON_SOURCE).read_bytes()).hexdigest()
    for path in ("scripts/trade_blocker_policy.py", "scripts/verify_srpp_report_calculations.py",
                 "scripts/us_tactical_evidence.py", "scripts/us_report_api.py",
                 "scripts/verify_srpp_us_report_calculations.py"):
        planning_hashes["SRPP/" + path] = hashlib.sha256((srpp_root / path).read_bytes()).hexdigest()
    legacy["calculations"]["cathayUsFundingPlanning"] = {
        "calculationId": "CATHAY_US_FUNDING_PLANNING", "sourceSha256": planning_hashes}
    return canonical(legacy)


def generate(srpp_root: Path, check: bool) -> str:
    # Separate builds use one NY session calendar. Only the backend copy is authored.
    session_times = (ROOT / SESSION_TIMES_SOURCE).read_bytes()
    mirror = ROOT / SESSION_TIMES_MIRROR
    if mirror.is_symlink():
        raise ValueError("FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT: " + SESSION_TIMES_MIRROR)
    if not mirror.is_file() or mirror.read_bytes() != session_times:
        if check:
            raise ValueError("FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT: " + SESSION_TIMES_MIRROR)
        mirror.parent.mkdir(parents=True, exist_ok=True)
        mirror.write_bytes(session_times)
    manifest = expected(srpp_root)
    catalog = CATALOG.read_text()
    if len(MARKER.findall(catalog)) != 1:
        raise ValueError("FORMULA_V3_GENERATED_MARKER_INVALID")
    literal = "    public static final String MANIFEST_JSON_V3 = " + json.dumps(manifest, ensure_ascii=False) + ";\n"
    rendered = MARKER.sub(lambda _: literal, catalog)
    wanted = manifest + "\n"
    if check:
        if (not FIXTURE.is_file() or FIXTURE.read_text() != wanted or catalog != rendered
                or not BFF_MIRROR.is_file() or BFF_MIRROR.read_text() != wanted):
            raise ValueError("FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT")
    else:
        FIXTURE.write_text(wanted)
        CATALOG.write_text(rendered)
        BFF_MIRROR.parent.mkdir(parents=True, exist_ok=True)
        BFF_MIRROR.write_text(wanted)
    return hashlib.sha256(manifest.encode()).hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--srpp-root", required=True, type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    if not args.srpp_root.is_absolute() or not args.srpp_root.is_dir():
        parser.error("--srpp-root must be an existing absolute directory")
    try:
        digest = generate(args.srpp_root, args.check)
    except (OSError, ValueError, json.JSONDecodeError) as error:
        print(f"SRPP_FORMULA_V3_FAIL:{error}", file=sys.stderr)
        return 1
    print(f"SRPP_FORMULA_V3_{'CHECK' if args.check else 'GENERATED'}_PASS:{digest}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
