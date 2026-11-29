-- OpenAPI 1.43.0 (ADR-0008 addendum 47).
-- Sign-ins: a public ID (the session hash never leaves the server) and a rough device name from a fixed list.
ALTER TABLE auth_sessions ADD COLUMN id UUID NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE auth_sessions ADD CONSTRAINT auth_sessions_id_key UNIQUE (id);
ALTER TABLE auth_sessions ADD COLUMN device VARCHAR(40)
    CHECK (device IS NULL OR device ~ '^[A-Za-z ]{1,40}$');

-- Undelivered emails: an editor can dismiss one from the list; given-up messages are kept 30 days (MailWorker.cleanup).
ALTER TABLE email_outbox ADD COLUMN failure_dismissed_at TIMESTAMPTZ;
ALTER TABLE email_outbox ADD CONSTRAINT email_outbox_dismissed_only_failed
    CHECK (failure_dismissed_at IS NULL OR failed_at IS NOT NULL);
CREATE INDEX email_outbox_failed_idx ON email_outbox (failed_at) WHERE failed_at IS NOT NULL;
