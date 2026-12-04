-- The role a login is acting as (role-limited access tokens). NULL means "not chosen": access
-- tokens then carry the user's most specialised role. The role is checked against user_roles every
-- time a token is issued, so a stored role the user has since lost is simply ignored.
ALTER TABLE identity_merchant.refresh_tokens ADD COLUMN active_role VARCHAR(20);

ALTER TABLE identity_merchant.refresh_tokens ADD CONSTRAINT chk_refresh_tokens_active_role
    CHECK (active_role IS NULL OR active_role IN ('CUSTOMER', 'MERCHANT', 'COURIER', 'DISPATCHER'));
