-- V13: Public Instagram User Portal (DM OTP auth) + Deadline & Work Reminders

CREATE TABLE IF NOT EXISTS dm_user_accounts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    igsid VARCHAR(120) NOT NULL UNIQUE,
    instagram_username VARCHAR(120),
    display_name VARCHAR(200),
    profile_pic_url TEXT,
    last_login_at TIMESTAMPTZ,
    pending_reminder_reel_id UUID REFERENCES reels(id) ON DELETE SET NULL,
    pending_reminder_prompt TEXT,
    pending_reminder_deadline_at TIMESTAMPTZ,
    pending_reminder_at TIMESTAMPTZ,
    pending_reminder_set_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_dm_user_accounts_username ON dm_user_accounts(LOWER(instagram_username));

CREATE TABLE IF NOT EXISTS dm_auth_challenges (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    instagram_username VARCHAR(120) NOT NULL,
    igsid VARCHAR(120) NOT NULL,
    otp_code VARCHAR(16) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    used BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_dm_auth_challenges_lookup
    ON dm_auth_challenges(LOWER(instagram_username), used, created_at DESC);

CREATE TABLE IF NOT EXISTS user_reminders (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    igsid VARCHAR(120) NOT NULL,
    instagram_username VARCHAR(120),
    reel_id UUID REFERENCES reels(id) ON DELETE SET NULL,
    title VARCHAR(300) NOT NULL,
    description TEXT,
    action_url TEXT,
    deadline_at TIMESTAMPTZ,
    remind_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    source VARCHAR(40) NOT NULL DEFAULT 'WEB_PORTAL',
    sent_at TIMESTAMPTZ,
    last_error TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_user_reminders_igsid ON user_reminders(igsid, remind_at ASC);
CREATE INDEX IF NOT EXISTS idx_user_reminders_due ON user_reminders(status, remind_at ASC);
