-- A device that could not be woken because its push service was briefly unavailable is tried again (MailWorker).
-- retry_at: when the next attempt is due, or, while one is under way, when it counts as lost. retries: attempts since
-- the last new message, for the growing waits.
ALTER TABLE push_subscriptions
    ADD COLUMN retry_at TIMESTAMPTZ,
    ADD COLUMN retries INTEGER NOT NULL DEFAULT 0 CHECK (retries >= 0);
CREATE INDEX push_subscriptions_retry ON push_subscriptions (retry_at) WHERE retry_at IS NOT NULL;
