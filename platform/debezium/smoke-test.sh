#!/usr/bin/env bash
# Self-contained infrastructure test. Never use an existing Compose project's volumes.
set -euo pipefail

cd "$(dirname "$0")/../.."
project="payment-risk-cdc-test-$$"
compose=(docker compose --project-name "$project" -f platform/compose.local.yaml -f platform/debezium/compose.smoke.yaml --profile cdc)
connect_url="http://127.0.0.1:18083"
cleanup() {
  "${compose[@]}" down -v --remove-orphans
}
trap cleanup EXIT

"${compose[@]}" up -d --wait --wait-timeout 120 postgres kafka connect
"${compose[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U payment_risk -d payment_risk \
  < services/payment-orchestrator-service/src/main/resources/db/migration/V1__create_payment_authorization_tables.sql
"${compose[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U payment_risk -d payment_risk \
  < platform/debezium/create-publication.sql

curl --fail --silent --show-error --retry 30 --retry-all-errors --retry-delay 2 \
  "$connect_url/connector-plugins" > /dev/null
curl --fail-with-body --silent --show-error -X PUT -H 'Content-Type: application/json' \
  --data @platform/debezium/outbox-connector.json "$connect_url/connectors/payment-risk-outbox/config" > /dev/null

ready=false
for attempt in $(seq 1 60); do
  status=$(curl --fail --silent --show-error "$connect_url/connectors/payment-risk-outbox/status" || true)
  if jq -e '.connector.state == "RUNNING" and (.tasks | length == 1 and all(.[]; .state == "RUNNING"))' \
      <<< "$status" > /dev/null 2>&1 &&
      [[ "$("${compose[@]}" exec -T postgres psql -At -U payment_risk -d payment_risk \
          -c "SELECT active FROM pg_replication_slots WHERE slot_name = 'payment_risk_outbox_cdc'")" == "t" ]]; then
    ready=true
    break
  fi
  sleep 2
done
if [[ "$ready" != true ]]; then
  echo "Debezium task or replication slot did not become ready" >&2
  echo "$status" >&2
  "${compose[@]}" logs connect
  exit 1
fi

"${compose[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U payment_risk -d payment_risk <<'SQL'
BEGIN;
INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, event_type, schema_version,
  producer, correlation_id, payload_json, status, occurred_at, created_at)
VALUES ('evt_rollback', 'PAYMENT', 'pay_smoke', 'PaymentAuthorized', 'v1',
  'test', 'corr_smoke', '{"test":"rollback"}', 'PENDING', now(), now());
ROLLBACK;
INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, event_type, schema_version,
  producer, correlation_id, payload_json, status, occurred_at, created_at)
VALUES ('evt_cdc_smoke', 'PAYMENT', 'pay_smoke', 'PaymentAuthorized', 'v1',
  'test', 'corr_smoke', '{"test":"must-not-be-replicated"}', 'PENDING', now(), now());
UPDATE outbox_events SET status = 'PUBLISHED' WHERE event_id = 'evt_cdc_smoke';
SQL

# The source connector creates the topic asynchronously.
topic=payment-risk-cdc.public.outbox_events
topic_ready=false
for attempt in $(seq 1 30); do
  if "${compose[@]}" exec -T kafka /opt/kafka/bin/kafka-topics.sh \
      --bootstrap-server kafka:29092 --list 2>/dev/null | grep -Fxq "$topic"; then
    topic_ready=true
    break
  fi
  sleep 2
done
[[ "$topic_ready" == true ]] || { echo "CDC topic was not created" >&2; exit 1; }

# Kafka console consumer exits on inactivity. The assertion, not its timeout code,
# determines success; a second record would fail this check.
records=$("${compose[@]}" exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:29092 --topic "$topic" --from-beginning --timeout-ms 15000 --max-messages 2 || true)
jq -s -e 'length == 1 and .[0].op == "c" and
  .[0].after == {"event_id":"evt_cdc_smoke"}' <<< "$records"
echo "Debezium CDC smoke test passed."
