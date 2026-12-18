package dev.kavrin.paymentrisk.outbox.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kavrin.paymentrisk.outbox.application.OutboxRelayWorker;
import dev.kavrin.paymentrisk.shared.messaging.MessagingObservability;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class KafkaOutboxCdcConsumerTest {

    private final OutboxRelayWorker relay = mock(OutboxRelayWorker.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final KafkaOutboxCdcConsumer consumer = new KafkaOutboxCdcConsumer(
            new ObjectMapper(), relay, new MessagingObservability(meterRegistry));

    @Test
    void shouldRelayCommittedInsertByEventId() {
        when(relay.runForEvent("evt_1")).thenReturn(Mono.empty());

        StepVerifier.create(consumer.handle(record("""
                {"op":"c","after":{"event_id":"evt_1"}}
                """))).verifyComplete();

        verify(relay).runForEvent("evt_1");
        assertThat(notifications("handled")).isEqualTo(1.0);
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
        assertThat(notifications("failed")).isZero();
    }

    @Test
    void shouldSkipMalformedInsertWithoutFailingTheListener() {
        StepVerifier.create(consumer.handle(record("""
                {"op":"c","after":{}}
                """))).verifyComplete();

        verifyNoInteractions(relay);
        assertThat(notifications("failed")).isEqualTo(1.0);
    }

    @Test
    void shouldSkipUnparsableNotificationWithoutFailingTheListener() {
        StepVerifier.create(consumer.handle(record("not json"))).verifyComplete();

        verifyNoInteractions(relay);
        assertThat(notifications("failed")).isEqualTo(1.0);
    }

    @Test
    void shouldLeaveRowToScheduledRelayWhenClaimFails() {
        when(relay.runForEvent("evt_1")).thenReturn(Mono.error(new IllegalStateException("database unavailable")));

        StepVerifier.create(consumer.handle(record("""
                {"op":"c","after":{"event_id":"evt_1"}}
                """))).verifyComplete();

        assertThat(notifications("failed")).isEqualTo(1.0);
    }

    @Test
    void shouldStopWaitingForASlowRelayAfterTheTimeout() {
        when(relay.runForEvent("evt_1")).thenReturn(Mono.never());

        StepVerifier.withVirtualTime(() -> consumer.handle(record("""
                        {"op":"c","after":{"event_id":"evt_1"}}
                        """)))
                .expectSubscription()
                .thenAwait(KafkaOutboxCdcConsumer.HANDLE_TIMEOUT.plus(Duration.ofSeconds(1)))
                .verifyComplete();

        assertThat(notifications("failed")).isEqualTo(1.0);
    }

    private double notifications(String result) {
        var counter = meterRegistry.find("payment_risk_outbox_cdc_notifications_total")
                .tag("result", result)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>("payment-risk-cdc.public.outbox_events", 0, 0, null, value);
    }
}
