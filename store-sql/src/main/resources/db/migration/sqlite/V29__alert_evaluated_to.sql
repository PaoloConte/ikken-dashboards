-- Where the last span a condition's evaluation judged ends (contract 09 §3, ADR 0037): the next evaluation judges
-- those missed since. NULL until it is evaluated, and after an edit that leaves nothing to catch up.
ALTER TABLE alert_conditions ADD COLUMN evaluated_to BIGINT;
