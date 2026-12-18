# Debezium-triggered transactional outbox

This optional integration adds PostgreSQL logical decoding to the existing Java outbox relay.
It does not replace the business publisher or use Debezium's Outbox Event Router SMT: the current
relay owns the event envelope, custom topic mapping, Kafka headers, database publish status and
retry policy.

```mermaid
flowchart LR
    API[Payment orchestrator] -->|same transaction| DB[(PostgreSQL: payment + outbox)]
    DB -->|committed inserts / pgoutput| CDC[Debezium Kafka Connect]
    CDC -->|event ID only| TOPIC[Internal CDC topic]
    TOPIC -->|notification| RELAY[Java outbox relay]
    RELAY -->|atomic claim, then status update| DB
    RELAY -->|existing envelope and headers| KAFKA[Business Kafka topics]
    TIMER[Scheduled fallback] --> RELAY
```

## Local setup

Prerequisites: Docker Compose, curl, Java 25 and the project's existing dependencies.

1. Run `make platform-up`, then `make spring-run` to apply Flyway migrations.
   Run the Go scorer as usual if exercising payment authorization.
2. Run `make cdc-up` and `make cdc-register`. The latter creates the publication and
   registers the connector with Kafka Connect. Registration is repeatable with the same configuration.
3. Run `make cdc-status` until the connector and its task both report `RUNNING`.
4. Restart Spring with both relay flags enabled. Increase the polling interval if you want to
   observe CDC-driven delivery separately from the fallback (for example 60 seconds):

   ```bash
   PAYMENT_RISK_OUTBOX_RELAY_ENABLED=true \
   PAYMENT_RISK_OUTBOX_RELAY_CDC_ENABLED=true \
   PAYMENT_RISK_OUTBOX_RELAY_FIXED_DELAY_MILLIS=60000 \
   make spring-run
   ```

5. Authorize a payment (see the [end-to-end self-test](../testing/end-to-end-platform-self-test.md)).
   Inspect the internal CDC topic:

   ```bash
   docker compose -f platform/compose.local.yaml exec kafka \
     /opt/kafka/bin/kafka-console-consumer.sh \
     --bootstrap-server kafka:29092 \
     --topic payment-risk-cdc.public.outbox_events --from-beginning
   ```

   Committed inserts produce an envelope containing `op: "c"` and
   `after.event_id`. The event body is not replicated. Inspect existing business topics
   and the outbox operations endpoint for the resulting publish status. The business event still
   uses the original event ID and aggregate ID key.

## Verification

- `make java-test` includes the CDC listener tests and PostgreSQL claim integration tests.
- `bash platform/debezium/smoke-test.sh` exercises the real PostgreSQL-to-Kafka path on an
  isolated Compose project. It checks that an insert reaches Kafka without payment payloads,
  and that a rolled-back insert and a later update do not generate notifications.
  The script requires Docker Compose 2.24.4 or newer, curl, and jq and removes only its disposable Compose project's volumes.
- A repeated notification or a race with polling cannot claim the same pending row twice.
  The existing status-based claim makes the single Java publisher authoritative.

## Delivery and recovery

- The connector uses `snapshot.mode=no_data`: it starts streaming new committed inserts.
  The scheduled relay handles pending records that existed before CDC registration, or records
  missed during an outage. Failed rows remain subject to the existing retry/backoff policy.
- CDC is for low-latency notification, not exactly-once delivery. Consumers still deduplicate
  on the business event ID. A crash after Kafka accepts a business event but before the
  database status update is the same failure window as in the original polling relay.
  Existing `PUBLISHING` rows abandoned by crashed workers still require operational recovery;
  this change does not add a lease-reclamation mechanism.
- A notification is best effort. If the listener cannot parse it, cannot claim the row, or waits
  longer than 30 seconds, it logs a warning, increments
  `payment_risk_outbox_cdc_notifications_total{result="failed"}` and moves on. It does not retry,
  so one bad record cannot block the partition. The row stays `PENDING` and the scheduled relay
  publishes it. A rising `failed` count means CDC no longer lowers latency: check the connector.
- The publication is insert-only and limited to the outbox event ID. This avoids
  status-update feedback loops and prevents the CDC topic from carrying the payment payload.
  Keep connectors and their publication under infrastructure management; changing the publication
  or deleting the replication slot changes the streaming semantics.
- Kafka Connect keeps offsets and configuration in Kafka's internal topics, persisted in the
  existing Kafka volume. Stop the connector before dropping or replacing its logical slot.

## Operations and cloud deployment

This repository's Compose configuration is for local development. It binds the Connect REST
API to loopback and uses the existing development credentials and a single Kafka broker.
It is not a production deployment template.

In a managed environment:

- Enable logical replication on PostgreSQL, provision an insert-only publication and a dedicated
  replication role with CONNECT, REPLICATION and only the schema/table access needed for the
  outbox. Use secret management and TLS for database and Kafka credentials.
- Configure Connect's broker endpoints, worker config/offset/status topics and replication
  factors for the cluster. Keep the Connect REST endpoint private and authenticated.
- Provision the CDC topic (one partition is sufficient for the notification stream) and grant
  the connector write access and the orchestrator read access. Configure the listener topic/group
  using `PAYMENT_RISK_OUTBOX_RELAY_CDC_TOPIC` and `PAYMENT_RISK_OUTBOX_RELAY_CDC_CONSUMER_GROUP`.
- Check capacity and monitor connector/task state, Kafka consumer lag, and PostgreSQL replication
  slot activity and retained WAL. For example:

  ```sql
  SELECT slot_name, active,
         pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)) AS retained_wal
  FROM pg_replication_slots
  WHERE slot_name = 'payment_risk_outbox_cdc';
  ```

  Size and bound WAL retention according to the cluster's recovery goals. A stopped
  logical slot can retain WAL even when the Java fallback is publishing normally.
- To return to polling-only, turn off `PAYMENT_RISK_OUTBOX_RELAY_CDC_ENABLED` and leave
  `PAYMENT_RISK_OUTBOX_RELAY_ENABLED=true`. Restore the normal polling interval.
  Stop and remove the connector, then drop its replication slot/publication only after verifying
  that other consumers don't depend on them and that the polling relay is healthy.

References: [Debezium PostgreSQL connector](https://debezium.io/documentation/reference/stable/connectors/postgresql.html),
[Debezium tutorial](https://debezium.io/documentation/reference/stable/tutorial.html).
