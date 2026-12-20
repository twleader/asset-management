--liquibase formatted sql
--changeset steven:v1.178.0-exchange-rate-precision
--comment: Keep the fifth decimal of KRW cash quotes. Earlier rows have no verified field selection.
ALTER TABLE exchange_rate_history
    ALTER COLUMN buy_rate TYPE NUMERIC(11,5),
    ALTER COLUMN sell_rate TYPE NUMERIC(11,5),
    ADD COLUMN IF NOT EXISTS quote_basis VARCHAR(8)
        CONSTRAINT ck_exchange_rate_history_quote_basis CHECK (quote_basis IN ('SPOT', 'CASH'));

UPDATE app_feature
   SET display_name = '匯率查詢'
 WHERE code = '/exchange-rate' AND display_name = '台幣兌美元';
