-- When the user chose their account type (Customer, or Merchant/Courier by applying).
-- NULL only for a new Google user who has not chosen yet: the frontend then asks them.
-- Choosing never grants a role; MERCHANT and COURIER still need a dispatcher's approval.
ALTER TABLE identity_merchant.users ADD COLUMN account_type_chosen_at TIMESTAMPTZ;

-- Accounts that already exist keep going straight to their own pages.
UPDATE identity_merchant.users SET account_type_chosen_at = created_at WHERE account_type_chosen_at IS NULL;
