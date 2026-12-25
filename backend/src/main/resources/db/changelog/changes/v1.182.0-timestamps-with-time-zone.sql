--liquibase formatted sql

--changeset steven:v1.182.0-timestamps-with-time-zone splitStatements:false
-- Task 704：62 個時間點欄位改為 timestamptz。各欄依原寫入端的時鐘解讀，只改型別，代表的時刻不變。
-- 台北：LocalDateTime.now() 與 SQL now()（JVM 時區為 Asia/Taipei）。UTC：Hibernate 的 Instant 與明確綁定 UTC 者。
-- 市場：警示觸發時間，依同列 market。欄位已是 timestamptz 時略過，因此可重跑。
-- ALTER TYPE 不會觸發列層級 trigger，不可變收據表不需停用保護。
DO $$
DECLARE
    tgt RECORD;
    col_default TEXT;
    expr TEXT;
BEGIN
    FOR tgt IN
        SELECT * FROM (VALUES
            ('app_user','created_at','TAIPEI'), ('app_user','updated_at','TAIPEI'),
            ('asset_transaction_export_schedule','last_run_at','TAIPEI'),
            ('asset_transaction_export_schedule','updated_at','TAIPEI'),
            ('asset_transaction_export_schedule','gdrive_last_run_at','TAIPEI'),
            ('backup_record','modified_at','TAIPEI'), ('backup_record','created_at','TAIPEI'),
            ('backup_setting','updated_at','TAIPEI'),
            ('blog_publish_credential','access_token_expires_at','TAIPEI'),
            ('blog_publish_credential','connected_at','TAIPEI'),
            ('blog_publish_credential','updated_at','TAIPEI'),
            ('broker_trade_report_import','created_at','TAIPEI'),
            ('broker_trade_report_receipt','created_at','TAIPEI'),
            ('commodity_export_schedule','last_run_at','TAIPEI'),
            ('commodity_export_schedule','updated_at','TAIPEI'),
            ('commodity_export_schedule','gdrive_last_run_at','TAIPEI'),
            ('crawler_export_setting','updated_at','UTC'), ('crawler_export_setting','gdrive_last_run_at','UTC'),
            ('crawler_schedule','updated_at','UTC'),
            ('exchange_rate_export_schedule','last_run_at','TAIPEI'),
            ('exchange_rate_export_schedule','updated_at','TAIPEI'),
            ('exchange_rate_export_schedule','gdrive_last_run_at','TAIPEI'),
            ('export_schedule_setting','last_run_at','TAIPEI'),
            ('export_schedule_setting','updated_at','TAIPEI'),
            ('export_schedule_setting','gdrive_last_run_at','TAIPEI'),
            ('fubon_etf_holdings_snapshot','fetched_at','UTC'), ('fubon_etf_holdings_snapshot','updated_at','UTC'),
            ('fund_dividend_history','fetched_at','UTC'), ('fund_nav','fetched_at','UTC'),
            ('index_export_schedule','last_run_at','TAIPEI'),
            ('index_export_schedule','updated_at','TAIPEI'),
            ('index_export_schedule','gdrive_last_run_at','TAIPEI'),
            ('market_analysis_send_time','created_at','UTC'),
            ('market_analysis_setting','updated_at','TAIPEI'),
            ('notification_recipient','created_at','TAIPEI'), ('notification_recipient','updated_at','TAIPEI'),
            ('realized_gain_export_schedule','last_run_at','TAIPEI'),
            ('realized_gain_export_schedule','updated_at','TAIPEI'),
            ('realized_gain_export_schedule','gdrive_last_run_at','TAIPEI'),
            ('stock_alert','last_triggered_at','MARKET'),
            ('stock_alert','created_at','TAIPEI'), ('stock_alert','updated_at','TAIPEI'),
            ('stock_alert_export_setting','last_run_at','TAIPEI'),
            ('stock_alert_export_setting','gdrive_last_run_at','TAIPEI'),
            ('stock_alert_export_setting','created_at','TAIPEI'),
            ('stock_alert_export_setting','updated_at','TAIPEI'),
            ('stock_alert_group','last_triggered_at','MARKET'),
            ('stock_alert_group','created_at','TAIPEI'), ('stock_alert_group','updated_at','TAIPEI'),
            ('stock_alert_trigger','triggered_at','MARKET'), ('stock_alert_trigger','created_at','TAIPEI'),
            ('stock_dividend_history','updated_at','TAIPEI'),
            ('trading_calendar_export_schedule','last_run_at','TAIPEI'),
            ('trading_calendar_export_schedule','updated_at','TAIPEI'),
            ('trading_calendar_export_schedule','gdrive_last_run_at','TAIPEI'),
            ('trading_radar_export_setting','last_run_at','TAIPEI'),
            ('trading_radar_export_setting','updated_at','TAIPEI'),
            ('trading_radar_export_setting','gdrive_last_run_at','TAIPEI'),
            ('trading_radar_export_setting','blog_last_run_at','TAIPEI'),
            ('trading_radar_export_time','updated_at','TAIPEI'),
            ('trading_radar_notification_setting','created_at','TAIPEI'),
            ('trading_radar_notification_setting','updated_at','TAIPEI')
        ) AS t(tbl, col, clock)
    LOOP
        CONTINUE WHEN NOT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = tgt.tbl AND column_name = tgt.col
              AND data_type = 'timestamp without time zone');

        SELECT pg_get_expr(d.adbin, d.adrelid) INTO col_default
        FROM pg_attrdef d JOIN pg_attribute a ON a.attrelid = d.adrelid AND a.attnum = d.adnum
        WHERE d.adrelid = format('public.%I', tgt.tbl)::regclass AND a.attname = tgt.col;

        expr := CASE tgt.clock
            WHEN 'TAIPEI' THEN format('%I AT TIME ZONE ''Asia/Taipei''', tgt.col)
            WHEN 'UTC' THEN format('%I AT TIME ZONE ''UTC''', tgt.col)
            ELSE format('%I AT TIME ZONE CASE market WHEN ''美股'' THEN ''America/New_York'' '
                        'WHEN ''英股'' THEN ''Europe/London'' ELSE ''Asia/Taipei'' END', tgt.col)
        END;

        IF col_default IS NOT NULL THEN
            EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I DROP DEFAULT', tgt.tbl, tgt.col);
        END IF;
        EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I TYPE timestamp with time zone USING %s',
                       tgt.tbl, tgt.col, expr);
        IF col_default IS NOT NULL THEN
            EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I SET DEFAULT %s', tgt.tbl, tgt.col, col_default);
        END IF;
    END LOOP;
END $$;
--rollback empty
