-- V17: Knowledge Hub intelligence, freshness/link health, smart collections, and conflict tracking
ALTER TABLE extracted_knowledge_items
    ADD COLUMN IF NOT EXISTS link_status VARCHAR(20) NOT NULL DEFAULT 'UNKNOWN',
    ADD COLUMN IF NOT EXISTS link_http_code INT,
    ADD COLUMN IF NOT EXISTS last_verified_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS collection_tag VARCHAR(60) NOT NULL DEFAULT 'GENERAL',
    ADD COLUMN IF NOT EXISTS conflict_note TEXT;

CREATE INDEX IF NOT EXISTS idx_eki_link_status ON extracted_knowledge_items(link_status);
CREATE INDEX IF NOT EXISTS idx_eki_collection_tag ON extracted_knowledge_items(collection_tag);
