package dev.kavrin.paymentrisk.outbox.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kavrin.paymentrisk.outbox.application.OutboxRelayWorker;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Consumes identifier-only Debezium notifications. The existing relay owns
 * business topic routing, envelopes, retries and publication status.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "payment-risk.outbox.relay",
        name = {"enabled", "cdc-enabled"}, havingValue = "true")
public class KafkaOutboxCdcConsumer {

    private final ObjectMapper objectMapper;
    private final OutboxRelayWorker relay;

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
        handle(record).block();
    }

    Mono<Void> handle(ConsumerRecord<String, String> record) {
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
