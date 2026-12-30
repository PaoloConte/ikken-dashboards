-- A destination's options (contract 09 §1): what a policy may choose for it. A Slack destination's option is a name
-- and a Slack ID to tag; the destination keeps them in settings.options, and a policy keeps the ids of the options it
-- chose for each destination in alert_policy_destinations.options, a JSON list (NULL when none).
-- The Slack IDs a destination tagged until now (settings.mentions) become options, each named and identified by its
-- Slack ID, and every policy sending there chooses them all: who is tagged does not change.
ALTER TABLE alert_policy_destinations ADD COLUMN options TEXT;
UPDATE alert_policy_destinations p SET options = (d.settings::jsonb -> 'mentions')::text
FROM alert_destinations d
WHERE d.id = p.destination_id AND (d.settings::jsonb -> 'mentions') IS NOT NULL;
UPDATE alert_destinations SET settings = (
    (settings::jsonb - 'mentions') || jsonb_build_object('options', (
        SELECT jsonb_agg(jsonb_build_object('id', m, 'name', m, 'slack_id', m))
        FROM jsonb_array_elements_text(settings::jsonb -> 'mentions') AS m
    ))
)::text WHERE (settings::jsonb -> 'mentions') IS NOT NULL;
