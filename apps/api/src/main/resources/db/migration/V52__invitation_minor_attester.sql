-- Security review 2026-12-03 (ADR-0008 addendum 52): each child an invitation names records the editor who attested
-- the relationship (the one who created the invitation, or who accepted the child's application that added it). On
-- acceptance a child is linked only while that editor still holds EDIT_MEMBERS, and the audit names that editor.
-- No foreign key, like member_invitations.created_by_account_id: the account may be removed later.
ALTER TABLE member_invitation_minors ADD COLUMN attested_by_account_id UUID;

UPDATE member_invitation_minors m
SET attested_by_account_id = i.created_by_account_id
FROM member_invitations i
WHERE i.id = m.invitation_id;
