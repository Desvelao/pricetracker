-- Invite lookups by space (leave, revoke), by creator (account deletion) and by expiry (cleanup at sign-in).
CREATE INDEX invite_space ON invite (space_id);
CREATE INDEX invite_created_by ON invite (created_by);
CREATE INDEX invite_expires ON invite (expires_at);
