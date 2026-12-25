#!/usr/bin/env python3
"""Hermetic formula identity tests; never registers a policy or touches production."""
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

REPO = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("formula_v3", REPO / "scripts/generate-srpp-formula-v3.py")
GEN = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(GEN)


class FormulaV3Test(unittest.TestCase):
    def test_exact_sources_are_required_and_check_never_repairs_drift(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "asset-management"
            srpp = Path(directory) / "SRPP"
            fixture = root / "spec/fixtures/srpp_formula_manifest_v3.json"
            fixture.parent.mkdir(parents=True)
            (fixture.parent / "srpp_formula_manifest_v2.json").write_bytes(
                (REPO / "spec/fixtures/srpp_formula_manifest_v2.json").read_bytes())
            for source in GEN.JAVA_SOURCES:
                path = root / source
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("// isolated synthetic source\n")
            python_source = srpp / GEN.PYTHON_SOURCE
            python_source.parent.mkdir(parents=True)
            python_source.write_text("# isolated synthetic source\n")
            # The current manifest also binds reserve, named BUY and SELL
            # implementations. Build the complete declared source tree rather
            # than quietly relying on files from the developer's worktree.
            current = json.loads((REPO / "spec/fixtures/srpp_formula_manifest_v3.json").read_text())
            declared = {name for value in current["calculations"].values()
                        for name in value.get("sourceSha256", {})}
            declared.update("asset-management/" + name for name in GEN.ASSET_JAVA_SOURCES)
            declared.update("asset-management/" + name for name in GEN.ZERO_TARGET_JAVA_SOURCES)
            declared.update("SRPP/" + name for name in GEN.ZERO_TARGET_PYTHON_SOURCES)
            declared.update("asset-management/" + name for name in GEN.CATHAY_PLANNING_JAVA_SOURCES)
            declared.add("SRPP/" + GEN.CATHAY_PLANNING_PYTHON_SOURCE)
            tactical_python = ("scripts/us_tactical_evidence.py", "scripts/us_report_api.py",
                               "scripts/verify_srpp_us_report_calculations.py")
            declared.update("SRPP/" + name for name in tactical_python)
            bear_sources = (
                "asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppTwBearHistory.java",
                "asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportProducerScheduler.java",
                "asset-management/backend/src/main/java/com/steven/assets/repository/AssetTransactionRepository.java",
                "SRPP/scripts/tw_bear_ledger.py",
            )
            declared.update(bear_sources)
            service = "backend/src/main/java/com/steven/assets/service/srpp/"
            external = "external-materials-service/src/main/java/com/steven/assets/externalmaterials/"
            session_sources = {
                "dividendStabilization": (service + "decision/DailyDecisionCalculator.java",
                                          service + "report/SrppReportModuleCalculator.java"),
                "satelliteBuild": (service + "report/SrppOrderPlanV2.java",
                                   service + "report/SrppReportExtraCaptureAdapter.java"),
                "reserveAllocation": (service + "report/SrppReportShortUsCalculator.java",),
                "zeroTargetHighZoneExit": (
                    service + "report/SrppZeroTargetHighZoneExitCalculator.java",
                    service + "report/SrppReportExtraCaptureAdapter.java",
                    "bff/src/main/java/com/steven/assets/bff/publicsrpp/SrppZeroTargetExitValidator.java",
                    external + "service/PricePoller.java",
                    "backend/src/main/java/com/steven/assets/repository/JdbcUsCompletedPriceBasisRepository.java",
                    "backend/src/main/java/com/steven/assets/service/port/UsCompletedPriceBasisReadPort.java",
                    "backend/src/main/java/com/steven/assets/service/UsCompletedPriceBasis.java",
                    external + "client/PriceFetchClient.java",
                    external + "client/UsLiveQuoteFetcher.java",
                    external + "client/UsNasdaqTransport.java",
                    external + "client/UsPriceBasisSources.java",
                    external + "service/UsPriceBasisProducer.java",
                    external + "service/UsPriceBasisProof.java",
                ),
            }
            declared.update("asset-management/" + name for names in session_sources.values() for name in names)
            for name in declared:
                prefix, relative = name.split("/", 1)
                destination = (root if prefix == "asset-management" else srpp) / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                comment = "//" if prefix == "asset-management" else "#"
                destination.write_text(f"{comment} isolated synthetic source {name}\n")
            catalog = root / "Catalog.java"
            catalog.write_text("class Catalog {\n    // BEGIN GENERATED D218 FORMULA V3\n    // END GENERATED D218 FORMULA V3\n}\n")
            calendar = root / service / "us/UsSessionTimes.java"
            mirror = root / "external-materials-service/src/main/java/com/steven/assets/service/srpp/us/UsSessionTimes.java"
            original_calendar = b"// NY session calendar\r\n"
            calendar.write_bytes(original_calendar)
            mirror.unlink(missing_ok=True)
            with patch.object(GEN, "ROOT", root), patch.object(GEN, "FIXTURE", fixture), patch.object(GEN, "CATALOG", catalog), patch.object(GEN, "BFF_MIRROR", root / "bff/mirror.json"):
                with self.assertRaisesRegex(ValueError, "FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT: .*UsSessionTimes"):
                    GEN.generate(srpp, True)
                self.assertFalse(mirror.exists())
                digest = GEN.generate(srpp, False)
                self.assertEqual(digest, GEN.generate(srpp, True))
                before = fixture.read_bytes()
                value = json.loads(before)
                self.assertEqual(original_calendar, mirror.read_bytes())
                zero_hashes = value["calculations"]["zeroTargetHighZoneExit"]["sourceSha256"]
                for path in (calendar, mirror):
                    self.assertEqual(hashlib.sha256(original_calendar).hexdigest(),
                                     zero_hashes[path.relative_to(directory).as_posix()])
                mirror.write_bytes(b"// NY session calendar\n")
                with self.assertRaisesRegex(ValueError, "FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT: .*UsSessionTimes"):
                    GEN.generate(srpp, True)
                self.assertEqual(b"// NY session calendar\n", mirror.read_bytes())
                self.assertEqual(original_calendar, calendar.read_bytes())
                self.assertEqual(before, fixture.read_bytes())
                self.assertEqual(digest, GEN.generate(srpp, False))
                self.assertEqual(original_calendar, mirror.read_bytes())
                self.assertEqual("ASSET_MGMT_SRPP_V3", value["formulaVersion"])
                reserve = value["calculations"]["reserveAllocation"]
                self.assertEqual("REAL_TWD_RESERVE_ALLOCATION_D222", reserve["calculationId"])
                self.assertIn("SRPP/scripts/reserve_allocation.py", reserve["sourceSha256"])
                for name in bear_sources:
                    with self.subTest(bear_source=name):
                        source = Path(directory) / name
                        original = source.read_bytes()
                        self.assertEqual(hashlib.sha256(original).hexdigest(), reserve["sourceSha256"][name])
                        source.write_bytes(original + b"changed\n")
                        with self.assertRaisesRegex(ValueError, "FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT"):
                            GEN.generate(srpp, True)
                        self.assertEqual(before, fixture.read_bytes())
                        source.write_bytes(original)
                self.assertEqual(digest, GEN.generate(srpp, True))
                self.assertEqual({
                    "asset-management/backend/src/main/java/com/steven/assets/service/UsCompletedAssetValuation.java",
                    "asset-management/backend/src/main/java/com/steven/assets/service/PriceQueryService.java",
                    "asset-management/backend/src/main/java/com/steven/assets/service/StockPriceService.java",
                    "asset-management/backend/src/main/java/com/steven/assets/service/srpp/us/UsReportCalendar.java",
                    "asset-management/backend/src/main/java/com/steven/assets/service/srpp/us/UsSessionTimes.java",
                    "asset-management/backend/src/main/java/com/steven/assets/service/LatestAssetsSnapshotService.java",

                    "asset-management/backend/src/main/java/com/steven/assets/service/LatestAssetsService.java",
                }, set(value["calculations"]["assets"]["sourceSha256"]))
                expected_dividend_sources = {"asset-management/" + source for source in GEN.JAVA_SOURCES}
                expected_dividend_sources.add("SRPP/" + GEN.PYTHON_SOURCE)
                self.assertEqual(expected_dividend_sources,
                                 set(value["calculations"]["dividendStabilization"]["sourceSha256"]))
                self.assertEqual("ZERO_TARGET_HIGH_ZONE_EXIT_D236", value["calculations"]["zeroTargetHighZoneExit"]["calculationId"])
                self.assertIn("SRPP/scripts/correction_dip.py", value["calculations"]["zeroTargetHighZoneExit"]["sourceSha256"])
                for scope, paths in session_sources.items():
                    for name in paths:
                        with self.subTest(scope=scope, session_source=name):
                            self.assertEqual(hashlib.sha256((root / name).read_bytes()).hexdigest(),
                                             value["calculations"][scope]["sourceSha256"]["asset-management/" + name])
                day_sources = (external + "service/port/UsDividendDaySource.java",
                               external + "client/NasdaqDividendCalendarClient.java",
                               external + "service/DividendPersister.java")
                for name in day_sources:
                    self.assertIn("asset-management/" + name,
                                  value["calculations"]["zeroTargetHighZoneExit"]["sourceSha256"])
                planning = value["calculations"]["cathayUsFundingPlanning"]
                self.assertEqual("CATHAY_US_FUNDING_PLANNING", planning["calculationId"])
                for cls in ("UsReportPublisher", "UsReportFingerprint", "UsTacticalCalculator",
                            "UsTacticalAccountPort", "UsTacticalAccountCapture", "UsTacticalEvidenceCapture",
                            "UsTacticalMarketFacts", "UsTacticalPlanEvidence", "UsTacticalPrivateEvidence"):
                    name = service + "us/" + cls + ".java"
                    self.assertEqual(hashlib.sha256((root / name).read_bytes()).hexdigest(),
                                     planning["sourceSha256"]["asset-management/" + name])
                self.assertEqual({"asset-management/" + source for source in GEN.CATHAY_PLANNING_JAVA_SOURCES}
                                 | {"SRPP/" + GEN.CATHAY_PLANNING_PYTHON_SOURCE,
                                    "SRPP/scripts/trade_blocker_policy.py",
                                    "SRPP/scripts/verify_srpp_report_calculations.py",
                                    *("SRPP/" + name for name in tactical_python)},
                                 set(planning["sourceSha256"]))
                python_source.write_text("# changed isolated source\n")
                with self.assertRaisesRegex(ValueError, "FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT"):
                    GEN.generate(srpp, True)
                self.assertEqual(before, fixture.read_bytes())
                self.assertNotEqual(digest, GEN.generate(srpp, False))
                for name in (
                        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportMediumDipCalculator.java",
                        "backend/src/main/java/com/steven/assets/service/srpp/report/SrppNamedRadarSellCalculator.java",
                        "backend/src/main/java/com/steven/assets/service/srpp/report/FileSrppReportConsumerState.java",
                        "external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/VooCompletedEvidenceProof.java",
                        *GEN.ASSET_JAVA_SOURCES,
                        GEN.ZERO_TARGET_JAVA_SOURCES[0],
                        *day_sources,
                        *dict.fromkeys(path for paths in session_sources.values() for path in paths),
                        *GEN.CATHAY_PLANNING_JAVA_SOURCES,
                        "bff/src/main/java/com/steven/assets/bff/publicsrpp/SrppCompletionReserveAllocation.java"):
                    source = root / name
                    source.write_text("// changed independent strategy source\n")
                    with self.assertRaisesRegex(ValueError, "FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT"):
                        GEN.generate(srpp, True)
                    GEN.generate(srpp, False)
                for name in (GEN.CATHAY_PLANNING_PYTHON_SOURCE, *tactical_python):
                    with self.subTest(planning_source=name):
                        before = fixture.read_bytes()
                        (srpp / name).write_text("# changed independent planning source\n")
                        with self.assertRaisesRegex(ValueError, "FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT"):
                            GEN.generate(srpp, True)
                        self.assertEqual(before, fixture.read_bytes())
                        GEN.generate(srpp, False)
                (root / GEN.JAVA_SOURCES[0]).unlink()
                with self.assertRaises(FileNotFoundError):
                    GEN.generate(srpp, True)


if __name__ == "__main__":
    unittest.main()
