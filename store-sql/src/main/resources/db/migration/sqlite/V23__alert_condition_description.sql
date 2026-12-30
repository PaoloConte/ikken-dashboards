-- A condition's description and severity (contract 09 §1, owner 2026-10-26): shown in notifications and on the pages.
ALTER TABLE alert_conditions ADD COLUMN description TEXT;
ALTER TABLE alert_conditions ADD COLUMN severity TEXT NOT NULL DEFAULT 'warning';
