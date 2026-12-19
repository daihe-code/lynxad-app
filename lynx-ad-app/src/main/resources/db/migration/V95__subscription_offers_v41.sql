-- Historical quotes and contracts keep the exact SKU JSON and settlement rules signed at checkout.
ALTER TABLE billing_contract_quote ADD COLUMN buyer_id VARCHAR(36);
ALTER TABLE billing_contract_quote ADD COLUMN offer_campaign VARCHAR(24);
CREATE TABLE billing_offer_claim (
 subject_key VARCHAR(64) NOT NULL,
 campaign VARCHAR(24) NOT NULL,
 actor_id VARCHAR(36) NOT NULL,
 tenant_id VARCHAR(36) NOT NULL,
 quote_id VARCHAR(36) NOT NULL UNIQUE,
 reserved_until TIMESTAMP(3) WITH TIME ZONE NOT NULL,
 redeemed_at TIMESTAMP(3) WITH TIME ZONE,
 PRIMARY KEY(subject_key,campaign)
);
CREATE INDEX idx_offer_actor ON billing_offer_claim(actor_id,campaign);
ALTER TABLE billing_checkout ADD COLUMN rules_digest VARCHAR(64);
ALTER TABLE billing_checkout ADD COLUMN quote_digest VARCHAR(64);
ALTER TABLE workspace_point_order ADD COLUMN terms_version VARCHAR(32);
UPDATE billing_plan SET list_price_fen=9900,ad_account_limit=2 WHERE code='P0';
UPDATE billing_plan SET list_price_fen=89900,ad_account_limit=5 WHERE code='P1';
UPDATE billing_plan SET list_price_fen=199900,ad_account_limit=10 WHERE code='P2';
UPDATE billing_plan SET list_price_fen=599900,ad_account_limit=20 WHERE code='P3';
UPDATE billing_plan SET list_price_fen=299900,ad_account_limit=20 WHERE code='E1';
UPDATE billing_plan SET list_price_fen=599900,ad_account_limit=50 WHERE code='E2';
UPDATE billing_plan SET list_price_fen=1199900,ad_account_limit=100 WHERE code='E3';
