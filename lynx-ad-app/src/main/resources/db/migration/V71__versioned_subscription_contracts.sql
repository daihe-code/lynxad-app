-- Append-only quote/checkout facts; historical orders and legacy subscriptions are not migrated.
CREATE TABLE billing_contract_quote (
 id VARCHAR(36) PRIMARY KEY,
 tenant_id VARCHAR(36) NOT NULL,
 action VARCHAR(12) NOT NULL,
 sku_json TEXT NOT NULL,
 term VARCHAR(8) NOT NULL,
 amount_fen INT NOT NULL,
 bonus_points BIGINT NOT NULL,
 source_fingerprint VARCHAR(96) NOT NULL,
 coverage_start TIMESTAMPTZ,
 coverage_end TIMESTAMPTZ,
 anchor_day INT,
 status VARCHAR(24) NOT NULL,
 created_at TIMESTAMPTZ NOT NULL,
 expires_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_contract_quote_tenant ON billing_contract_quote(tenant_id,status,created_at);
CREATE INDEX idx_contract_quote_pending ON billing_contract_quote(status,created_at);

CREATE TABLE billing_contract (
 id VARCHAR(36) PRIMARY KEY,
 tenant_id VARCHAR(36) NOT NULL,
 sku_json TEXT NOT NULL,
 term VARCHAR(8) NOT NULL,
 annual_bps INT NOT NULL,
 anchor_day INT NOT NULL,
 starts_at TIMESTAMPTZ NOT NULL,
 ends_at TIMESTAMPTZ NOT NULL,
 status VARCHAR(24) NOT NULL,
 months_granted INT NOT NULL DEFAULT 0,
 next_grant_at TIMESTAMPTZ,
 version BIGINT NOT NULL DEFAULT 1,
 paid_fen INT NOT NULL,
 pay_method VARCHAR(16) NOT NULL
);
CREATE INDEX idx_contract_due ON billing_contract(status,next_grant_at);
CREATE INDEX idx_contract_tenant ON billing_contract(tenant_id,starts_at,ends_at);

INSERT INTO billing_plan(code,name,list_price_fen,ad_account_limit,sort_no,benefits_json,suitable_for) VALUES
('P0','个人体验版',19900,1,21,'[]','个人工作'),
('P1','个人入门版',89900,1,22,'[]','个人工作'),
('P2','个人专业版',249900,2,23,'[]','个人工作'),
('P3','个人高阶版',699900,5,24,'[]','个人工作'),
('E1','团队标准版',349900,5,25,'[]','团队协作'),
('E2','团队高阶版',649900,10,26,'[]','团队协作'),
('E3','团队尊享版',1199900,25,27,'[]','团队协作');
