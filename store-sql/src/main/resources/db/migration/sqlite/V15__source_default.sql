-- The source the logs page opens on when the address names none (contract 08 §1). At most one row holds it, which
-- the store keeps true by clearing the others as it saves; `default` is a reserved word in SQLite, hence the name.
ALTER TABLE sources ADD COLUMN is_default INTEGER NOT NULL DEFAULT 0;
