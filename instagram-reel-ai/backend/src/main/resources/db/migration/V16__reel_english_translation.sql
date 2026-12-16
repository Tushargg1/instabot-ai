-- V16: Cached English translations for non-English Reel summaries

ALTER TABLE reel_summaries
    ADD COLUMN IF NOT EXISTS title_en TEXT,
    ADD COLUMN IF NOT EXISTS summary_en TEXT,
    ADD COLUMN IF NOT EXISTS key_points_en JSONB,
    ADD COLUMN IF NOT EXISTS action_items_en JSONB,
    ADD COLUMN IF NOT EXISTS tools_en JSONB;
