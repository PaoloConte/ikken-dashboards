-- A connection's own timeouts and row limits by kind of query, as a JSON object (contract 03 §5); NULL = none.
ALTER TABLE connections ADD COLUMN limits TEXT;
