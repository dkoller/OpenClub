-- OpenAPI 1.45.0 (ADR-0008 addendum 50, decisions 90-92): invitations by email, invitations that make the invited
-- adult a guardian on acceptance, and a parent created and invited from a child's join request.

-- An invitation email holds the one-time link until it is sent; MailWorker clears the text afterwards.
ALTER TABLE email_outbox DROP CONSTRAINT email_outbox_kind_check;
ALTER TABLE email_outbox ADD CONSTRAINT email_outbox_kind_check
    CHECK (kind IN ('NEW_EVENTS', 'EVENT_CHANGED', 'EVENT_CANCELLED', 'ANNOUNCEMENT', 'SHIFT_REMINDER', 'HELPERS_WANTED',
                    'ANSWER_REMINDER', 'SQUAD_CALLED', 'TEAM_MESSAGE', 'INVITATION'));

-- The children the invited adult becomes guardian of when accepting (the editor attested the relationship).
CREATE TABLE member_invitation_minors (
    invitation_id UUID NOT NULL REFERENCES member_invitations(id) ON DELETE CASCADE,
    minor_member_id UUID NOT NULL REFERENCES members(id) ON DELETE CASCADE,
    PRIMARY KEY (invitation_id, minor_member_id)
);
CREATE INDEX member_invitation_minors_minor_idx ON member_invitation_minors (minor_member_id);

-- A child's application names the parent's date of birth, so accepting can create the parent's member record.
ALTER TABLE join_requests ADD COLUMN parent_date_of_birth DATE;
ALTER TABLE join_requests ADD CONSTRAINT join_requests_parent_birth_child_only
    CHECK (kind = 'CHILD' OR parent_date_of_birth IS NULL);
