--liquibase formatted sql

--changeset steven:v1.184.0-srpp-report-retention splitStatements:false
-- Task 707：三張報告計算表改為有期限保留。其他不可變表仍用 reject_srpp_immutable_update()。
CREATE OR REPLACE FUNCTION public.guard_srpp_report_retention() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE data_date date;
BEGIN
    IF TG_OP='UPDATE' THEN RAISE EXCEPTION '% is immutable; UPDATE is not allowed', TG_TABLE_NAME; END IF;
    IF current_setting('srpp.report_purge', true) IS DISTINCT FROM 'on' THEN
        RAISE EXCEPTION 'SRPP_REPORT_DELETE_REQUIRES_RETENTION';
    END IF;
    -- 不可把整列轉成 JSON 取日期，每列原文達數 MB。
    IF TG_TABLE_NAME='srpp_us_report_package' THEN data_date := OLD.session_date;
    ELSE data_date := OLD.trading_date;
    END IF;
    IF data_date >= (transaction_timestamp() AT TIME ZONE 'Asia/Taipei')::date - 10 THEN
        RAISE EXCEPTION 'SRPP_REPORT_WITHIN_RETENTION';
    END IF;
    RETURN OLD;
END;
$$;
DROP TRIGGER IF EXISTS trg_srpp_report_base_no_update ON public.srpp_report_calculation_base;
CREATE TRIGGER trg_srpp_report_base_no_update BEFORE DELETE OR UPDATE ON public.srpp_report_calculation_base FOR EACH ROW EXECUTE FUNCTION public.guard_srpp_report_retention();
DROP TRIGGER IF EXISTS trg_srpp_report_package_no_update ON public.srpp_report_calculation_package;
CREATE TRIGGER trg_srpp_report_package_no_update BEFORE DELETE OR UPDATE ON public.srpp_report_calculation_package FOR EACH ROW EXECUTE FUNCTION public.guard_srpp_report_retention();
DROP TRIGGER IF EXISTS trg_srpp_us_report_immutable ON public.srpp_us_report_package;
CREATE TRIGGER trg_srpp_us_report_immutable BEFORE DELETE OR UPDATE ON public.srpp_us_report_package FOR EACH ROW EXECUTE FUNCTION public.guard_srpp_report_retention();
--rollback DROP TRIGGER IF EXISTS trg_srpp_report_base_no_update ON public.srpp_report_calculation_base;
--rollback CREATE TRIGGER trg_srpp_report_base_no_update BEFORE DELETE OR UPDATE ON public.srpp_report_calculation_base FOR EACH ROW EXECUTE FUNCTION public.reject_srpp_immutable_update();
--rollback DROP TRIGGER IF EXISTS trg_srpp_report_package_no_update ON public.srpp_report_calculation_package;
--rollback CREATE TRIGGER trg_srpp_report_package_no_update BEFORE DELETE OR UPDATE ON public.srpp_report_calculation_package FOR EACH ROW EXECUTE FUNCTION public.reject_srpp_immutable_update();
--rollback DROP TRIGGER IF EXISTS trg_srpp_us_report_immutable ON public.srpp_us_report_package;
--rollback CREATE TRIGGER trg_srpp_us_report_immutable BEFORE DELETE OR UPDATE ON public.srpp_us_report_package FOR EACH ROW EXECUTE FUNCTION public.reject_srpp_immutable_update();
--rollback DROP FUNCTION IF EXISTS public.guard_srpp_report_retention();
