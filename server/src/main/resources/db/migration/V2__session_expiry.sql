-- Sessions expire after a stretch of not being used; last_used_at is refreshed at most once an hour.
ALTER TABLE session ADD COLUMN last_used_at BIGINT;
