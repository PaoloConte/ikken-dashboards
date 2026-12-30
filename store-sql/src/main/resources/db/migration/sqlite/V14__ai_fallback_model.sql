-- The model a chat turn moves to when the main one is rate limited (ADR 0021); NULL when there is none.
ALTER TABLE ai_settings ADD COLUMN fallback_model TEXT;
