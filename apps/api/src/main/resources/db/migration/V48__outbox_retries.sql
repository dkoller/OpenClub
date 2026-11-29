-- Backend review 2026-11-29: email is retried for about 16 hours (8 attempts) instead of 45 minutes, and a message
-- that still fails is marked given up (its text cleared) instead of being dropped silently.
ALTER TABLE email_outbox DROP CONSTRAINT email_outbox_attempts_check;
ALTER TABLE email_outbox ADD CONSTRAINT email_outbox_attempts_check CHECK (attempts BETWEEN 0 AND 8);
ALTER TABLE email_outbox ADD COLUMN failed_at TIMESTAMPTZ;
ALTER TABLE email_outbox ADD CONSTRAINT email_outbox_failed_without_text CHECK (failed_at IS NULL OR (sent_at IS NULL AND body = ''));
