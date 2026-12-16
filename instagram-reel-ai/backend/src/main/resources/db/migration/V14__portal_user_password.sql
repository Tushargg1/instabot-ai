-- V14: Optional password authentication for Instagram User Portal accounts

ALTER TABLE dm_user_accounts
    ADD COLUMN IF NOT EXISTS password_hash VARCHAR(200),
    ADD COLUMN IF NOT EXISTS last_otp_verified_at TIMESTAMPTZ;
