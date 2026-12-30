-- The columns the logs page offers values of, as a JSON list (contract 08 §3c); NULL = the datasource names them.
ALTER TABLE sources ADD COLUMN facet_columns TEXT;
