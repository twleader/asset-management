package com.steven.assets.srpp;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Requirement 163／Task 452.4、476、588：歷史 V1/V2 與來源綁定 V3 manifest。
 *
 * <p>兩版 manifest 都固定在此；V1 常數與 digest 保留供舊 package 重播，V2 與已審核 fixture
 * 逐位元比對。registry 依版本做 JCS 精確比對。
 */
public final class SrppFormulaCatalog {
    private SrppFormulaCatalog() {}

    public static final String FORMULA_VERSION = "ASSET_MGMT_SRPP_V1";
    public static final String FORMULA_VERSION_V2 = "ASSET_MGMT_SRPP_V2";
    public static final String FORMULA_VERSION_V3 = "ASSET_MGMT_SRPP_V3";
    public static final String CURRENT_FORMULA_VERSION = FORMULA_VERSION_V3;

    public static final String CALC_ASSETS = "ASSET_MGMT_ASSETS_RECON_V1";
    public static final String CALC_ALLOCATION = "ASSET_MGMT_TOTAL_EXPOSURE_V1";
    public static final String CALC_CASH_INCOME = "ASSET_MGMT_GROSS_INCOME_V1";
    public static final String CALC_ASSETS_V2 = "ASSET_MGMT_ASSETS_RECON_V2";
    public static final String CALC_CASH_INCOME_V2 = "ASSET_MGMT_GROSS_INCOME_V2";
    public static final String CALC_FUNDING = "ASSET_MGMT_FUNDING_UNAVAILABLE_V1";
    public static final String CALC_TECHNICALS = "ASSET_MGMT_TECHNICALS_UNAVAILABLE_V1";

    public static final String MANIFEST_JSON = "{\"schema\":\"SRPP_FORMULA_MANIFEST_V1\",\"formulaVersion\":\"ASSET_MGMT_SRPP_V1\","
            + "\"calculations\":{"
            + "\"assets\":{\"calculationId\":\"ASSET_MGMT_ASSETS_RECON_V1\","
            + "\"inputs\":\"LatestAssetsDto.Response(snapshot,liveAssets,targetPriceComplete)\","
            + "\"revisionProjection\":\"SNAPSHOT_DETAIL_EXCLUDING_DISPLAY_FIELDS_V1\","
            + "\"dataAsOf\":\"MIN_LIVE_STOCK_UPDATED_AT_V1\","
            + "\"tolerance\":\"max(0.01,max(abs(detail),abs(reported))*0.0001)\","
            + "\"depositInterest\":\"SnapshotAggregateCalculator.depositEstimatedInterest\"},"
            + "\"allocation\":{\"calculationId\":\"ASSET_MGMT_TOTAL_EXPOSURE_V1\",\"assetKey\":\"ASSET_KEY_V1\","
            + "\"division\":\"MathContext(34,HALF_EVEN)\"},"
            + "\"cashIncome\":{\"calculationId\":\"ASSET_MGMT_GROSS_INCOME_V1\",\"netCalculation\":\"NOT_VERIFIED\"},"
            + "\"funding\":{\"calculationId\":\"ASSET_MGMT_FUNDING_UNAVAILABLE_V1\",\"status\":\"CALCULATOR_NOT_VERIFIED\"},"
            + "\"completedTechnicals\":{\"calculationId\":\"ASSET_MGMT_TECHNICALS_UNAVAILABLE_V1\","
            + "\"status\":\"CALCULATOR_NOT_VERIFIED\"}},"
            + "\"timezone\":\"Asia/Taipei\",\"offsetLessTimezone\":\"Asia/Taipei\",\"decimal\":\"canonical-string\","
            + "\"hash\":\"RFC8785-JCS+SHA-256\"}";

    // 與 spec/fixtures/srpp_formula_manifest_v2.json 的 JCS 位元組及 golden digest 逐位元比對。
    public static final String MANIFEST_JSON_V2 = "{\"calculations\":{\"allocation\":{\"assetKey\":\"ASSET_KEY_V1\",\"calculationId\":\"ASSET_MGMT_TOTAL_EXPOSURE_V1\",\"division\":\"MathContext(34,HALF_EVEN)\"},\"assets\":{\"calculationId\":\"ASSET_MGMT_ASSETS_RECON_V2\",\"dataAsOf\":\"MIN_LIVE_STOCK_UPDATED_AT_V1\",\"depositInterest\":\"SnapshotAggregateCalculator.depositEstimatedInterest\",\"depositNullRatePolicy\":\"ORDINARY_UNAVAILABLE_TRANSIT_ZERO_V2\",\"inputs\":\"LatestAssetsDto.Response(snapshot,liveAssets,targetPriceComplete)\",\"revisionProjection\":\"SNAPSHOT_DETAIL_EXCLUDING_DISPLAY_FIELDS_V1\",\"tolerance\":\"max(0.01,max(abs(detail),abs(reported))*0.0001)\"},\"cashIncome\":{\"calculationId\":\"ASSET_MGMT_GROSS_INCOME_V2\",\"depositNullRatePolicy\":\"ORDINARY_UNAVAILABLE_TRANSIT_ZERO_V2\",\"netCalculation\":\"NOT_VERIFIED\"},\"completedTechnicals\":{\"calculationId\":\"ASSET_MGMT_TECHNICALS_UNAVAILABLE_V1\",\"status\":\"CALCULATOR_NOT_VERIFIED\"},\"funding\":{\"calculationId\":\"ASSET_MGMT_FUNDING_UNAVAILABLE_V1\",\"status\":\"CALCULATOR_NOT_VERIFIED\"}},\"decimal\":\"canonical-string\",\"formulaVersion\":\"ASSET_MGMT_SRPP_V2\",\"hash\":\"RFC8785-JCS+SHA-256\",\"offsetLessTimezone\":\"Asia/Taipei\",\"schema\":\"SRPP_FORMULA_MANIFEST_V2\",\"timezone\":\"Asia/Taipei\"}";

    // BEGIN GENERATED D218 FORMULA V3
    public static final String MANIFEST_JSON_V3 = "{\"calculations\":{\"allocation\":{\"assetKey\":\"ASSET_KEY_V1\",\"calculationId\":\"ASSET_MGMT_TOTAL_EXPOSURE_V1\",\"division\":\"MathContext(34,HALF_EVEN)\"},\"assets\":{\"calculationId\":\"ASSET_MGMT_ASSETS_RECON_V2\",\"dataAsOf\":\"MIN_LIVE_STOCK_UPDATED_AT_V1\",\"depositInterest\":\"SnapshotAggregateCalculator.depositEstimatedInterest\",\"depositNullRatePolicy\":\"ORDINARY_UNAVAILABLE_TRANSIT_ZERO_V2\",\"inputs\":\"LatestAssetsDto.Response(snapshot,liveAssets,targetPriceComplete)\",\"revisionProjection\":\"SNAPSHOT_DETAIL_EXCLUDING_DISPLAY_FIELDS_V1\",\"tolerance\":\"max(0.01,max(abs(detail),abs(reported))*0.0001)\"},\"cashIncome\":{\"calculationId\":\"ASSET_MGMT_GROSS_INCOME_V2\",\"depositNullRatePolicy\":\"ORDINARY_UNAVAILABLE_TRANSIT_ZERO_V2\",\"netCalculation\":\"NOT_VERIFIED\"},\"completedTechnicals\":{\"calculationId\":\"ASSET_MGMT_TECHNICALS_UNAVAILABLE_V1\",\"status\":\"CALCULATOR_NOT_VERIFIED\"},\"dividendStabilization\":{\"calculationId\":\"DIVIDEND_TOPUP_D218_COMPLETED_TWO_SESSIONS_FIXED_WAVE_CUMULATIVE_BUDGET\",\"sourceSha256\":{\"SRPP/scripts/dividend_stabilization.py\":\"2a5c47e261eb83d560ace9a37591d5e958423e0447ec9c9dd896823972a19f5e\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/decision/D238Subaccounts.java\":\"aee7a9e6ad15dd5e1a95810dd43fe7e97c0b1eb58f7308633026e7e035f808ba\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/decision/DailyDecisionCalculator.java\":\"aa28d4c49fdfaec4a7b52302c9a130f6e21fc0781c7e810b348ccfcf80eaabe7\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/decision/DecisionInputCaptureAdapter.java\":\"4445003ae31102bf5d96536dfc475982a914da17f17a20bef30edf8f3608d279\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppDividendStabilization.java\":\"d3fe87bab027b27f9ac52d420bf7e3a76d90120983a9bae802bc6749afd1a591\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportFubonOverlay.java\":\"9bcf62e4a12f8b08eadef742c21731db042dd94ef3cbe072576523f11a53f1b0\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java\":\"9ff18d945cd13fc8333f9e67035a0fa372bbf31c851c79eeecc51b2ddc711d7d\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportTopupSizing.java\":\"49bd65bb7d90c7cc4d32f9f650e5c420066df2b916d4a5f94199c04963a61f97\"}},\"funding\":{\"calculationId\":\"ASSET_MGMT_FUNDING_UNAVAILABLE_V1\",\"status\":\"CALCULATOR_NOT_VERIFIED\"},\"namedCashRotation\":{\"calculationId\":\"NAMED_CASH_ROTATION_D223\",\"sourceSha256\":{\"SRPP/scripts/execution_policy.py\":\"16fb30de344493be599d89541f0f76ee985bcd64996dada819bf0f701aad4a2d\",\"SRPP/scripts/named_cash_rotation.py\":\"ead695446e367c08249b68cfa1813f62a49746a4b7b34a4ae13369e379a97745\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppNamedCashBuyBudget.java\":\"777d85c1fe09f5212e8fde5240b8f7e65be6ddf1269f62d56d75e2c7b556a2d8\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppNamedRadarSellCalculator.java\":\"71ee7a5f29398703c3048eab0596c27d4dcb63b9835cbac1361aabb7b58d897c\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java\":\"9ff18d945cd13fc8333f9e67035a0fa372bbf31c851c79eeecc51b2ddc711d7d\",\"asset-management/backend/src/main/java/com/steven/assets/srpp/SrppNamedCashRotation.java\":\"d5be5b0246819c31c4a6086104e550e507ebe73a52fce7e13fb3ba4aecab3dc1\"}},\"reserveAllocation\":{\"calculationId\":\"REAL_TWD_RESERVE_ALLOCATION_D222\",\"sourceSha256\":{\"SRPP/scripts/reserve_allocation.py\":\"7a20e73868f804786eface316325aa98e3793496550d0c02897b2d576995f6d0\",\"asset-management/backend/src/main/java/com/steven/assets/service/DistributionAdjustedPriceService.java\":\"057fa20fd03970c1ad99fc959866f062146d4bf045a4e3835aefcb7c087b306c\",\"asset-management/backend/src/main/java/com/steven/assets/service/RadarCompletedPriceDrawdown.java\":\"c4a97f3ad00fee97de0f192d8e271a29f525d677bf79b1d9d392c687e3e99def\",\"asset-management/backend/src/main/java/com/steven/assets/service/RadarInputAssembler.java\":\"7731666038f60cf3f43c7400ed2e00da8666b5810d2d1d5cb30b084d8bb74c58\",\"asset-management/backend/src/main/java/com/steven/assets/service/TradingRadarService.java\":\"adeb2fff3dc5a9e63eca7ce2f6a56b972893e00c64879e0b440d45ed12a50ef1\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportExtraCaptureAdapter.java\":\"92a73163288d7b002549eb924f3f0e8c9c91b7324633c6e17efc092ef2e3417b\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportMediumDipCalculator.java\":\"62b7631f36bdae3941361dc9645e9f3048344913535e4f6d30c741d87bbaadf6\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java\":\"9ff18d945cd13fc8333f9e67035a0fa372bbf31c851c79eeecc51b2ddc711d7d\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportShortUsCalculator.java\":\"96ebd1fc56e0979960963c1a6a84575394709a644cd8ed5e12c12f19dd24cfdf\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportStateCalculator.java\":\"9fa1dbe181420f2464f4763a7ee995143e10f5c2d6107d42af9304a3ed9fc36f\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/VooCompletedEvidence.java\":\"3d06af413ecb94e2a5ece06148dc65b3abb78b8e36586b2e76b3b5942865ebdc\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/VooCompletedEvidenceReader.java\":\"3d8cfdf7fc2d85942c07d303e55eb91cd1ea0aa487f66adf995e72772ce24f1a\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/VooCompletedEvidenceRepository.java\":\"7d278f33a5d8d9fe4d37ac1a69a026baeef1da3f1b6024aae769ce149fcd9200\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/us/UsCoreSellCalculator.java\":\"953cca8a65af8c97572d0ce36a09909d83c6650f4658477ed091615e9ae6914e\",\"asset-management/backend/src/main/java/com/steven/assets/srpp/SrppModuleCalculator.java\":\"ebd81af943104f9fda9a7877af67556ed70301091ace7adc0793041eb0f270f7\",\"asset-management/backend/src/main/java/com/steven/assets/srpp/SrppPolicyDocument.java\":\"b05e62855bc1f6c4680196fabee67263f072ee49fe25bf6c644aefbcfae002be\",\"asset-management/backend/src/main/java/com/steven/assets/srpp/SrppReserveAllocation.java\":\"bc565a044d25e8816bbb91bb038d713c1d9eb5ba705dbbf03d8ee50f420e0611\",\"asset-management/external-materials-service/src/main/java/com/steven/assets/externalmaterials/client/VooCompletedEvidenceSources.java\":\"0234919290c9fb1232110a1335b79f4430e75d07aa1a43c408302a9fd8a5131c\",\"asset-management/external-materials-service/src/main/java/com/steven/assets/externalmaterials/model/marketdata/VooCompletedSourceWindow.java\":\"f9ccfa367526c2e444f8748695c724affba5cb3dee5b525995c91dcea5f1516d\",\"asset-management/external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/ClosePersister.java\":\"7378362ae86ea470248e329021ebf624f77fa7448711c4b450d885bf21acb18e\",\"asset-management/external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/VooCompletedEvidenceProducer.java\":\"f8081fc6d96a5a0e00f6a3836a04381790cf622fd25399392706cfede7c8a107\",\"asset-management/external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/VooCompletedEvidenceProof.java\":\"82783cb02cf00987fdbb45bf04b7ff441094a326c4990c1b3fc411198370a1e7\",\"asset-management/external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/VooCompletedEvidenceStore.java\":\"8a292ffc512f95f59544ed7b114d6180d75bc2390fd10703dfe4c16838663e4b\",\"asset-management/external-materials-service/src/main/java/com/steven/assets/externalmaterials/service/port/VooCompletedSourcePort.java\":\"17fa37a54cb89ad3269465ba5a40ccde7d00cf034e5175f10c8aa9cfcc45c572\"}},\"satelliteBuild\":{\"calculationId\":\"GLOBAL_EQUITY_SATELLITE_BUILD_D143_D234\",\"sourceSha256\":{\"SRPP/scripts/execution_policy.py\":\"16fb30de344493be599d89541f0f76ee985bcd64996dada819bf0f701aad4a2d\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java\":\"9ff18d945cd13fc8333f9e67035a0fa372bbf31c851c79eeecc51b2ddc711d7d\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportProducerScheduler.java\":\"127a2c031bd340176820a042e4b53360abc106927eac91a86bb79a32f464252e\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppSatelliteBuildCalculator.java\":\"0d3cc566e1cc86679fd8c1014c1a1839ebfff652fc0993655f109fb96ffa45e5\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppSatelliteBuildCapture.java\":\"ddf359d20f8cf75fca18d523173be6cf1dac9e35ea729a746b774c64e7641e66\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppSatelliteBuildPolicy.java\":\"9e808b22ff5a29a7fb7b786c44a390f5b6e9a241bd8ac44cd41a1ab492941f00\"}},\"taiwanCoreWatch\":{\"calculationId\":\"TW_CORE_WATCH_D174_VERIFIED_READ_PROJECTION\",\"sourceSha256\":{\"SRPP/scripts/core_sell_guard.py\":\"14b0c1f2822303d08df619df463ff21e3a762b545d9a6cd3fb8a682fd064e36e\",\"SRPP/scripts/seed_tw_core_watch_projection.py\":\"67e4283f4483a9980b0fd95b76ff8cc895d7c687bb341933df769547ebb04fcf\",\"SRPP/scripts/tw_core_watch_projection.py\":\"6a0bcb5a428820c7dc2a7e201e0700ac6858b62c779b0f64878538924a23a51f\",\"asset-management/backend/src/main/java/com/steven/assets/repository/SrppReportRepository.java\":\"1baaaa3e147c9bcfa5794f715cfbb46d651f207fe8478f8d7e279125315f4da8\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/FileSrppReportConsumerState.java\":\"4b66f20966011a9cc74373da51b8486ecd81101554a01e04392d2eb4c20197a5\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportConsumerStatePort.java\":\"99049661e2caa3d2fcdc050a624b2c46d8f78e074b290cd9e43ec7f979862aae\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java\":\"9ff18d945cd13fc8333f9e67035a0fa372bbf31c851c79eeecc51b2ddc711d7d\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportProducerScheduler.java\":\"127a2c031bd340176820a042e4b53360abc106927eac91a86bb79a32f464252e\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportPublisher.java\":\"a598fa70ca378c965d9dd1a676c3a94bc1ca7a4e695ae581e74d9b5cb0cdded6\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/UnavailableSrppReportConsumerState.java\":\"6a3243eae7b1968de258fc575eaef148f871d36a5fd250836c91a47c82507665\"}},\"zeroTargetHighZoneExit\":{\"calculationId\":\"ZERO_TARGET_HIGH_ZONE_EXIT_D236\",\"sourceSha256\":{\"SRPP/scripts/correction_dip.py\":\"2be152e0466f3607b67fbed2dba5be6fa6954f122ac94102af22adf3155d63e9\",\"SRPP/scripts/execution_policy.py\":\"16fb30de344493be599d89541f0f76ee985bcd64996dada819bf0f701aad4a2d\",\"SRPP/scripts/reserve_allocation.py\":\"7a20e73868f804786eface316325aa98e3793496550d0c02897b2d576995f6d0\",\"SRPP/scripts/zero_target_high_zone_exit.py\":\"df834bdf5abcf2096877c0f91c6509f6bac3636aa52fe00873fcef90587f19bb\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppNamedRadarSellCalculator.java\":\"71ee7a5f29398703c3048eab0596c27d4dcb63b9835cbac1361aabb7b58d897c\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportExtraCaptureAdapter.java\":\"92a73163288d7b002549eb924f3f0e8c9c91b7324633c6e17efc092ef2e3417b\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppReportModuleCalculator.java\":\"9ff18d945cd13fc8333f9e67035a0fa372bbf31c851c79eeecc51b2ddc711d7d\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppZeroTargetExitContext.java\":\"9ebc9d95a2643434e155682c071048d49eb4d0ddad62ae670ce6c79ec6000999\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppZeroTargetHighZoneExitCalculator.java\":\"5b652e109499c4b3a216b381836d7ad3df1e4c6f2df1b408b5d8559c7a0b0a36\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppZeroTargetPortfolioFloor.java\":\"bf06c4d8cf1ae79e9523266e3887f7953221ded48bb5dc66098d6edf1f2bfc92\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/report/SrppZeroTargetProtection.java\":\"69ea64eeb8c6af90006f03be73a74c20dd7a2827eddba47ed8336ebbf798ddbf\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/us/UsCoreSellCalculator.java\":\"953cca8a65af8c97572d0ce36a09909d83c6650f4658477ed091615e9ae6914e\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/us/UsReportCalendar.java\":\"c26ca39e404047a366e8e26b46153fe81c565b9664fb833dc33aff8493d6d13e\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/us/UsReportCaptureAdapter.java\":\"f06bab38e3b5a45613268f68e12a7db2a11f595265540cd8a2facef7867f6283\",\"asset-management/backend/src/main/java/com/steven/assets/service/srpp/us/UsReportPublisher.java\":\"ec43d5501335c0d468e56c5bc6f87efbba5fd6e045eb5d02587c7fc8a5093a89\",\"asset-management/backend/src/main/java/com/steven/assets/srpp/SrppReserveAllocation.java\":\"bc565a044d25e8816bbb91bb038d713c1d9eb5ba705dbbf03d8ee50f420e0611\",\"asset-management/bff/src/main/java/com/steven/assets/bff/publicsrpp/SrppCompletionReserveAllocation.java\":\"be8d96b9eff160460a8d586a9bd77fdd4be79f09431f0c0376e80aa823fe47b9\",\"asset-management/bff/src/main/java/com/steven/assets/bff/publicsrpp/SrppZeroTargetExitValidator.java\":\"9b732cbac91b0103399aada085fe2eb29c32b1b4cfb3dfeb1cbfc187f5d55058\"}}},\"decimal\":\"canonical-string\",\"formulaVersion\":\"ASSET_MGMT_SRPP_V3\",\"hash\":\"RFC8785-JCS+SHA-256\",\"offsetLessTimezone\":\"Asia/Taipei\",\"schema\":\"SRPP_FORMULA_MANIFEST_V3\",\"timezone\":\"Asia/Taipei\"}";
    // END GENERATED D218 FORMULA V3

    private static final JsonNode MANIFEST = SrppJcs.parseStrict(MANIFEST_JSON);
    private static final String MANIFEST_JCS = SrppJcs.canonicalize(MANIFEST);
    private static final String FORMULA_SET_SHA256 = SrppJcs.sha256Hex(MANIFEST_JCS);
    private static final JsonNode MANIFEST_V2 = SrppJcs.parseStrict(MANIFEST_JSON_V2);
    private static final String MANIFEST_JCS_V2 = SrppJcs.canonicalize(MANIFEST_V2);
    private static final String FORMULA_SET_SHA256_V2 = SrppJcs.sha256Hex(MANIFEST_JCS_V2);
    private static final JsonNode MANIFEST_V3 = SrppJcs.parseStrict(MANIFEST_JSON_V3);
    private static final String MANIFEST_JCS_V3 = SrppJcs.canonicalize(MANIFEST_V3);
    private static final String FORMULA_SET_SHA256_V3 = SrppJcs.sha256Hex(MANIFEST_JCS_V3);

    /** 回傳 manifest 的深拷貝，呼叫端不得改動常數內容。 */
    public static JsonNode manifest() {
        return MANIFEST.deepCopy();
    }

    public static String manifestJcs() {
        return MANIFEST_JCS;
    }

    public static String formulaSetSha256() {
        return FORMULA_SET_SHA256;
    }

    public static boolean supported(String version) {
        return FORMULA_VERSION.equals(version) || supportsNullableDepositRates(version);
    }

    /** V3 inherits the reviewed V2 nullable-rate arithmetic without relabelling historical V1. */
    public static boolean supportsNullableDepositRates(String version) {
        return FORMULA_VERSION_V2.equals(version) || FORMULA_VERSION_V3.equals(version);
    }

    public static JsonNode manifest(String version) {
        requireSupported(version);
        if (FORMULA_VERSION_V3.equals(version)) return MANIFEST_V3.deepCopy();
        return FORMULA_VERSION_V2.equals(version) ? MANIFEST_V2.deepCopy() : manifest();
    }

    public static String manifestJcs(String version) {
        requireSupported(version);
        if (FORMULA_VERSION_V3.equals(version)) return MANIFEST_JCS_V3;
        return FORMULA_VERSION_V2.equals(version) ? MANIFEST_JCS_V2 : manifestJcs();
    }

    public static String formulaSetSha256(String version) {
        requireSupported(version);
        if (FORMULA_VERSION_V3.equals(version)) return FORMULA_SET_SHA256_V3;
        return FORMULA_VERSION_V2.equals(version) ? FORMULA_SET_SHA256_V2 : formulaSetSha256();
    }

    private static void requireSupported(String version) {
        if (!supported(version)) throw new IllegalArgumentException("Unsupported SRPP formula version");
    }
}
