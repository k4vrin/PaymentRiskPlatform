package dev.kavrin.paymentrisk.outbox.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kavrin.paymentrisk.outbox.application.OutboxRelayWorker;
import dev.kavrin.paymentrisk.shared.messaging.MessagingObservability;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;

/**
 * Consumes identifier-only Debezium notifications. The existing relay owns
 * business topic routing, envelopes, retries and publication status.
 *
 * <p>A notification is best effort. The scheduled relay is the safety net for
 * every pending row, so a notification that cannot be handled is logged,
 * counted and skipped. It is never retried by the listener container, because
 * a retry would block the partition and delay newer notifications.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "payment-risk.outbox.relay",
        name = {"enabled", "cdc-enabled"}, havingValue = "true")
public class KafkaOutboxCdcConsumer {

    /**
     * Upper bound for one notification. It must stay well below the consumer's
     * {@code max.poll.interval.ms} (5 minutes by default), or a slow database or
     * broker would make the group rebalance.
     */
    static final Duration HANDLE_TIMEOUT = Duration.ofSeconds(30);

    private final ObjectMapper objectMapper;
    private final OutboxRelayWorker relay;
    private final MessagingObservability observability;

    @KafkaListener(
            topics = "${payment-risk.outbox.relay.cdc-topic:payment-risk-cdc.public.outbox_events}",
            groupId = "${payment-risk.outbox.relay.cdc-consumer-group:outbox-cdc-relay}",
            properties = {
                    "auto.offset.reset=earliest",
                    "key.deserializer=org.apache.kafka.common.serialization.StringDeserializer",
                    "value.deserializer=org.apache.kafka.common.serialization.StringDeserializer"
            }
    )
    public void consume(ConsumerRecord<String, String> record) {
        // Runs on the listener container thread, not on a Reactor event loop,
        // so blocking here is allowed. The timeout keeps the thread bounded.
        handle(record).block(HANDLE_TIMEOUT.plusSeconds(1));
    }

    Mono<Void> handle(ConsumerRecord<String, String> record) {
        return notification(record)
                .timeout(HANDLE_TIMEOUT)
                .doOnSuccess(ignored -> observability.recordOutboxCdcNotification("handled"))
                .onErrorResume(error -> {
                    observability.recordOutboxCdcNotification("failed");
                    log.warn("Skipped outbox CDC notification topic={} partition={} offset={}; "
                                    + "the scheduled relay will publish the pending row. cause={}",
                            record.topic(), record.partition(), record.offset(), error.toString());
                    return Mono.empty();
                });
    }

    private Mono<Void> notification(ConsumerRecord<String, String> record) {
        if (record.value() == null) {
            return Mono.empty();
        }

        return Mono.fromCallable(() -> objectMapper.readTree(record.value()))
                .flatMap(change -> {
                    if (!"c".equals(change.path("op").asText())) {
                        return Mono.empty();
                    }

                    var eventId = change.path("after").path("event_id");
                    if (!eventId.isTextual() || eventId.asText().isBlank()) {
                        return Mono.error(new IllegalArgumentException("CDC insert is missing event_id"));
                    }

                    return relay.runForEvent(eventId.asText());
                });
    }
}
