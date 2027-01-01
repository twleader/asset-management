--liquibase formatted sql

--changeset steven:v1.186.0-carry-lent-holding-to-latest-snapshot
-- Task 728：新增快照時曾遺漏未還出借登錄。最新快照沒有任何登錄時，從同 owner 日期次大的快照原樣補齊，不再往前找。
INSERT INTO fubon_lent_holding (snapshot_id, broker_id, stock_code, lent_shares, reference_cash_shares,
    undeducted_shares, confirmed_at, revision, requires_reconfirmation)
SELECT latest.id, loan.broker_id, loan.stock_code, loan.lent_shares, loan.reference_cash_shares,
       loan.undeducted_shares, loan.confirmed_at, loan.revision, loan.requires_reconfirmation
  FROM (SELECT id,
               LAG(id) OVER (PARTITION BY owner_user_id ORDER BY snapshot_date) AS previous_id,
               ROW_NUMBER() OVER (PARTITION BY owner_user_id ORDER BY snapshot_date DESC) AS recency
          FROM asset_snapshot) latest
  JOIN fubon_lent_holding loan ON loan.snapshot_id = latest.previous_id AND loan.lent_shares > 0
 WHERE latest.recency = 1
   AND NOT EXISTS (SELECT 1 FROM fubon_lent_holding existing WHERE existing.snapshot_id = latest.id)
ON CONFLICT DO NOTHING;
--rollback empty
