-- Keep the original number on the completed case, not in the unique login namespace.
ALTER TABLE account_closure ADD COLUMN closed_phone VARCHAR(20);
ALTER TABLE sys_user MODIFY COLUMN phone VARCHAR(20) NULL;
ALTER TABLE sys_user ADD CONSTRAINT ck_sys_user_phone_required CHECK (phone IS NOT NULL OR status = 'DELETED');

-- An administrative deletion also sets DELETED. Only a completed self-closure releases a number.
UPDATE account_closure
SET closed_phone = (SELECT u.phone FROM sys_user u WHERE u.id = account_closure.user_id AND u.status = 'DELETED')
WHERE status = 'COMPLETED' AND closed_phone IS NULL;

UPDATE sys_user
SET phone = NULL
WHERE status = 'DELETED' AND EXISTS (
    SELECT 1 FROM account_closure c
    WHERE c.user_id = sys_user.id AND c.status = 'COMPLETED' AND c.closed_phone = sys_user.phone
);
