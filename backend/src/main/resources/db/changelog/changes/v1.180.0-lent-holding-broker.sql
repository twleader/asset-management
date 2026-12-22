--liquibase formatted sql
--changeset steven:v1.180.0-lent-holding-broker splitStatements:false
--comment: Task 693 keys lent positions by broker and records loans still included in cash shares.

ALTER TABLE fubon_lent_holding ADD COLUMN IF NOT EXISTS broker_id BIGINT;
ALTER TABLE fubon_lent_holding ADD COLUMN IF NOT EXISTS undeducted_shares BIGINT NOT NULL DEFAULT 0;

UPDATE fubon_lent_holding
   SET broker_id = (SELECT id FROM broker WHERE code = 'fubon')
 WHERE broker_id IS NULL;

DO $$
DECLARE
    loans CONSTANT regclass := 'fubon_lent_holding'::regclass;
    current_key RECORD;
BEGIN
    IF EXISTS (SELECT 1 FROM fubon_lent_holding WHERE broker_id IS NULL) THEN
        RAISE EXCEPTION 'fubon_lent_holding has rows but broker code fubon does not exist';
    END IF;
    ALTER TABLE fubon_lent_holding ALTER COLUMN broker_id SET NOT NULL;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                    WHERE conrelid = loans AND conname = 'fubon_lent_holding_broker_id_fkey') THEN
        ALTER TABLE fubon_lent_holding ADD CONSTRAINT fubon_lent_holding_broker_id_fkey
            FOREIGN KEY (broker_id) REFERENCES broker(id);
    END IF;

    SELECT conname, cardinality(conkey) AS width INTO current_key
      FROM pg_constraint WHERE conrelid = loans AND contype = 'p';
    IF current_key.width IS DISTINCT FROM 3 THEN
        IF current_key.conname IS NOT NULL THEN
            EXECUTE format('ALTER TABLE fubon_lent_holding DROP CONSTRAINT %I', current_key.conname);
        END IF;
        ALTER TABLE fubon_lent_holding ADD CONSTRAINT fubon_lent_holding_pkey
            PRIMARY KEY (snapshot_id, broker_id, stock_code);
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                    WHERE conrelid = loans AND conname = 'fubon_lent_holding_undeducted_shares_check') THEN
        ALTER TABLE fubon_lent_holding ADD CONSTRAINT fubon_lent_holding_undeducted_shares_check
            CHECK (undeducted_shares >= 0 AND undeducted_shares <= lent_shares
                AND undeducted_shares <= reference_cash_shares);
    END IF;
END
$$;
