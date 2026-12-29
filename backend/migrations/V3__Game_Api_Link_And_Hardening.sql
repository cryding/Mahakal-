-- MAHAKAL Production PostgreSQL Schema v3.0.0
-- Additive zero-downtime migration: dedicated api_link column on games
-- and composite index for analytics / reconciliation performance.

ALTER TABLE games
    ADD COLUMN IF NOT EXISTS api_link TEXT NOT NULL DEFAULT '';

-- Index for game status + deadline checks on active contest queries
CREATE INDEX IF NOT EXISTS idx_games_status_deadline ON games(status, entry_deadline);

-- Index for fast rate limit cleanup
CREATE INDEX IF NOT EXISTS idx_rate_limits_window ON rate_limits(window_start);
