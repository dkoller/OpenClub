-- A device that could not be woken because its push service was briefly unavailable is tried again (MailWorker).
-- retry_at: when the next attempt is due, or, while one is under way, when it counts as lost. retries: attempts since
-- the last new message, for the growing waits.
ALTER TABLE push_subscriptions
    ADD COLUMN retry_at TIMESTAMPTZ,
    ADD COLUMN retries INTEGER NOT NULL DEFAULT 0 CHECK (retries >= 0);
CREATE INDEX push_subscriptions_retry ON push_subscriptions (retry_at) WHERE retry_at IS NOT NULL;

-- The API's connections now use the club's time zone, where "7 days" across the spring clock change are 167 hours. The
-- API allows 7 x 24 hours, so the check counts hours: otherwise such an event could be neither saved nor changed.
ALTER TABLE team_events
    DROP CONSTRAINT team_events_check,
    ADD CONSTRAINT team_events_check CHECK (ends_at > starts_at AND ends_at <= starts_at + INTERVAL '168 hours');
