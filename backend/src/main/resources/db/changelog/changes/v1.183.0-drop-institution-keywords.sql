--liquibase formatted sql

--changeset steven:v1.183.0-drop-institution-keywords
-- Task 705：關鍵字只供已刪除的 Excel 匯入比對機構名稱，銀行與券商各移除一欄。
ALTER TABLE public.bank DROP COLUMN IF EXISTS keywords;
ALTER TABLE public.broker DROP COLUMN IF EXISTS keywords;
--rollback ALTER TABLE public.bank ADD COLUMN IF NOT EXISTS keywords character varying(200);
--rollback ALTER TABLE public.broker ADD COLUMN IF NOT EXISTS keywords character varying(200);
--rollback UPDATE public.bank AS b SET keywords = v.keywords FROM (VALUES
--rollback     ('fubon', '富邦,北富,Fubon'),
--rollback     ('cathay', '國泰,Cathay'),
--rollback     ('taishin', '台新,Richart,Taishin'),
--rollback     ('huanan', '華南,Hua Nan'),
--rollback     ('line', 'Line,LINE'),
--rollback     ('yuanta', '元大,Yuanta'),
--rollback     ('sinopac', '永豐,SinoPac'),
--rollback     ('dbs', '星展,DBS')
--rollback ) AS v(code, keywords) WHERE b.code = v.code;
--rollback UPDATE public.broker AS b SET keywords = v.keywords FROM (VALUES
--rollback     ('fubon', '富邦'),
--rollback     ('cathay', '國泰'),
--rollback     ('yuanta', '元大,Yuanta'),
--rollback     ('huanan', '華南')
--rollback ) AS v(code, keywords) WHERE b.code = v.code;
