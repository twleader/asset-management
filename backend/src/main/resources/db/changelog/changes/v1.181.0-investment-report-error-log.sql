--liquibase formatted sql
--changeset steven:v1.181.0-investment-report-error-log splitStatements:false
--comment: Task 699. Keep the operation identity immutable and reject a conflicting historical key.
INSERT INTO api_error_log_operation (source, operation_key, operation_label, display_order) VALUES
    ('OPEN_API', 'OPEN_SRPP_INVESTMENT_REPORTS', 'SRPP 投資報告歸檔', 260)
ON CONFLICT (source, operation_key) DO NOTHING;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM api_error_log_operation
        WHERE source = 'OPEN_API' AND operation_key = 'OPEN_SRPP_INVESTMENT_REPORTS'
          AND operation_label = 'SRPP 投資報告歸檔' AND display_order = 260
    ) THEN
        RAISE EXCEPTION 'OPEN_SRPP_INVESTMENT_REPORTS_OPERATION_CONFLICT';
    END IF;
END;
$$;
