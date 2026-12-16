-- V15: Persistent PostgreSQL cache for Reel thumbnail preview images

CREATE TABLE IF NOT EXISTS reel_thumbnails (
    reel_id UUID PRIMARY KEY REFERENCES reels(id) ON DELETE CASCADE,
    content_type VARCHAR(100) NOT NULL DEFAULT 'image/jpeg',
    image_bytes BYTEA NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
