--liquibase formatted sql
--changeset steven:v1.179.0-trading-radar-details-error-log splitStatements:false
--comment: Task 686. Keep the operation identity immutable and reject a conflicting historical key.
INSERT INTO api_error_log_operation (source, operation_key, operation_label, display_order) VALUES
    ('OPEN_API', 'OPEN_TRADING_RADAR_DETAILS', '台股批次交易雷達', 95)
ON CONFLICT (source, operation_key) DO NOTHING;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM api_error_log_operation
        WHERE source = 'OPEN_API' AND operation_key = 'OPEN_TRADING_RADAR_DETAILS'
          AND operation_label = '台股批次交易雷達' AND display_order = 95
    ) THEN
        RAISE EXCEPTION 'OPEN_TRADING_RADAR_DETAILS_OPERATION_CONFLICT';
    END IF;
END;
$$;
