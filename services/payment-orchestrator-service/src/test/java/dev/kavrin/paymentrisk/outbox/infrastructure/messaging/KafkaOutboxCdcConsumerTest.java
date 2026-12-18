package dev.kavrin.paymentrisk.outbox.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kavrin.paymentrisk.outbox.application.OutboxRelayWorker;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.mockito.Mockito.*;

class KafkaOutboxCdcConsumerTest {

    private final OutboxRelayWorker relay = mock(OutboxRelayWorker.class);
    private final KafkaOutboxCdcConsumer consumer = new KafkaOutboxCdcConsumer(new ObjectMapper(), relay);

    @Test
    void shouldRelayCommittedInsertByEventId() {
        when(relay.runForEvent("evt_1")).thenReturn(Mono.empty());

        StepVerifier.create(consumer.handle(record("""
                {"op":"c","after":{"event_id":"evt_1"}}
                """))).verifyComplete();

        verify(relay).runForEvent("evt_1");
    }

    @Test
    void shouldIgnoreUpdatesDeletesSnapshotsAndTombstones() {
        for (String op : new String[]{"u", "d", "r"}) {
            StepVerifier.create(consumer.handle(record("""
                    {"op":"%s","after":{"event_id":"evt_1"}}
                    """.formatted(op)))).verifyComplete();
        }
        StepVerifier.create(consumer.handle(record(null))).verifyComplete();

        verifyNoInteractions(relay);
    }

    @Test
    void shouldRejectMalformedInsert() {
        StepVerifier.create(consumer.handle(record("""
                {"op":"c","after":{}}
                """))).expectError(IllegalArgumentException.class).verify();

        verifyNoInteractions(relay);
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>("payment-risk-cdc.public.outbox_events", 0, 0, null, value);
    }
}
