ALTER TABLE account_closure ADD COLUMN sms_login_session_id VARCHAR(36);
CREATE UNIQUE INDEX uk_closure_sms_login_session ON account_closure(sms_login_session_id);
