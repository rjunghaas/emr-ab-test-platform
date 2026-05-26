-- Analytics database schema for Snowplow event data.
-- Run this against your RDS PostgreSQL instance before executing EMR_Test.py.
--
-- For local testing (Docker):
--   psql -h localhost -U remote -d scrubbed_data -f analytics_db_init.sql
--
-- For RDS:
--   psql -h <rds-endpoint> -U snowplow -d snowplow -f analytics_db_init.sql

CREATE TABLE IF NOT EXISTS public.events (
    user_id       TEXT        NOT NULL,
    timestamp     TEXT,
    event_name    TEXT,
    os            TEXT,
    experiment_id TEXT,
    variant_id    TEXT
);

-- Optional: index for common query patterns
CREATE INDEX IF NOT EXISTS idx_events_experiment ON public.events (experiment_id, variant_id);
CREATE INDEX IF NOT EXISTS idx_events_timestamp  ON public.events (timestamp);
