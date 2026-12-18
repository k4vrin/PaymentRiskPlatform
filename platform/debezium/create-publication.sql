-- Run after Flyway has created outbox_events.
-- Only event IDs and committed INSERTs are needed; never replicate payment payloads.
SELECT 'CREATE PUBLICATION payment_risk_outbox_cdc FOR TABLE public.outbox_events (event_id) WITH (publish = ''insert'')'
WHERE NOT EXISTS (
    SELECT 1 FROM pg_publication WHERE pubname = 'payment_risk_outbox_cdc'
)
\gexec
