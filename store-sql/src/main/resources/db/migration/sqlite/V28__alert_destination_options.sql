-- A destination's options (contract 09 §1): what a policy may choose for it. A Slack destination's option is a name
-- and a Slack ID to tag; the destination keeps them in settings.options, and a policy keeps the ids of the options it
-- chose for each destination in alert_policy_destinations.options, a JSON list (NULL when none).
-- The Slack IDs a destination tagged until now (settings.mentions) become options, each named and identified by its
-- Slack ID, and every policy sending there chooses them all: who is tagged does not change.
ALTER TABLE alert_policy_destinations ADD COLUMN options TEXT;
UPDATE alert_policy_destinations SET options = (
    SELECT json_extract(d.settings, '$.mentions') FROM alert_destinations d WHERE d.id = alert_policy_destinations.destination_id
);
UPDATE alert_destinations SET settings = json_remove(
    json_set(settings, '$.options', json((
        SELECT json_group_array(json_object('id', m.value, 'name', m.value, 'slack_id', m.value))
        FROM json_each(alert_destinations.settings, '$.mentions') m
    ))),
    '$.mentions'
) WHERE json_extract(settings, '$.mentions') IS NOT NULL;
