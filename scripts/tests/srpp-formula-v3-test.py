#!/usr/bin/env python3
"""Hermetic formula identity tests; never registers a policy or touches production."""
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
            root = Path(directory) / "asset"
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
            for name in declared:
                prefix, relative = name.split("/", 1)
                destination = (root if prefix == "asset-management" else srpp) / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_text("// isolated synthetic source\n" if prefix == "asset-management"
                                       else "# isolated synthetic source\n")
            catalog = root / "Catalog.java"
            catalog.write_text("class Catalog {\n    // BEGIN GENERATED D218 FORMULA V3\n    // END GENERATED D218 FORMULA V3\n}\n")
            with patch.object(GEN, "ROOT", root), patch.object(GEN, "FIXTURE", fixture), patch.object(GEN, "CATALOG", catalog), patch.object(GEN, "BFF_MIRROR", root / "bff/mirror.json"):
                digest = GEN.generate(srpp, False)
                self.assertEqual(digest, GEN.generate(srpp, True))
                before = fixture.read_bytes()
                value = json.loads(before)
                self.assertEqual("ASSET_MGMT_SRPP_V3", value["formulaVersion"])
                self.assertEqual({
                    "asset-management/backend/src/main/java/com/steven/assets/service/UsCompletedAssetValuation.java",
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
                external = "external-materials-service/src/main/java/com/steven/assets/externalmaterials/"
                day_sources = (external + "service/port/UsDividendDaySource.java",
                               external + "client/NasdaqDividendCalendarClient.java",
                               external + "service/DividendPersister.java")
                for name in day_sources:
                    self.assertIn("asset-management/" + name,
                                  value["calculations"]["zeroTargetHighZoneExit"]["sourceSha256"])
                planning = value["calculations"]["cathayUsFundingPlanning"]
                self.assertEqual("CATHAY_US_FUNDING_PLANNING", planning["calculationId"])
                self.assertEqual({"asset-management/" + source for source in GEN.CATHAY_PLANNING_JAVA_SOURCES}
                                 | {"SRPP/" + GEN.CATHAY_PLANNING_PYTHON_SOURCE,
                                    "SRPP/scripts/trade_blocker_policy.py",
                                    "SRPP/scripts/verify_srpp_report_calculations.py",
                                    "SRPP/scripts/verify_srpp_us_report_calculations.py"},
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
                        *GEN.CATHAY_PLANNING_JAVA_SOURCES,
                        "bff/src/main/java/com/steven/assets/bff/publicsrpp/SrppCompletionReserveAllocation.java"):
                    source = root / name
                    source.write_text("// changed independent strategy source\n")
                    with self.assertRaisesRegex(ValueError, "FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT"):
                        GEN.generate(srpp, True)
                    GEN.generate(srpp, False)
                (srpp / GEN.CATHAY_PLANNING_PYTHON_SOURCE).write_text("# changed independent planning source\n")
                with self.assertRaisesRegex(ValueError, "FORMULA_V3_SOURCE_OR_ARTIFACT_DRIFT"):
                    GEN.generate(srpp, True)
                GEN.generate(srpp, False)
                (root / GEN.JAVA_SOURCES[0]).unlink()
                with self.assertRaises(FileNotFoundError):
                    GEN.generate(srpp, True)


if __name__ == "__main__":
    unittest.main()
