package dev.kavrin.paymentrisk.outbox.application;

import dev.kavrin.paymentrisk.outbox.domain.OutboxEvent;
import dev.kavrin.paymentrisk.shared.messaging.MessagingObservability;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Instant;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "payment-risk.outbox.relay", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class OutboxRelayWorker {

    private final OutboxRelayProperties properties;
    private final OutboxRelayEventClaimer claimer;
    private final OutboxEventPublisher publisher;
    private final OutboxRelayStatusUpdater statusUpdater;
    private final OutboxProducerRetryPolicy retryPolicy;
    private final MessagingObservability observability;

    @Scheduled(fixedDelayString = "${payment-risk.outbox.relay.fixed-delay-millis:5000}")
    public void relayBatch() {
        runOnce().subscribe();
    }

    public Mono<Long> runOnce() {
        if (!properties.isEnabled()) {
            return Mono.just(0L);
        }

        var query = OutboxRelayQuery.builder()
                .now(Instant.now())
                .batchSize(properties.getBatchSize())
                .skipLocked(true)
                .build();

        return claimer.claimRelayCandidates(query, properties.getInstanceId())
                .concatMap(event -> publishClaimed(event).thenReturn(1L))
                .reduce(0L, Long::sum);
    }

    /**
     * CDC is a low-latency notification, not a second publisher. Claim only
     * the inserted pending row; polling still handles backlogs and retries.
     */
    public Mono<Void> runForEvent(String eventId) {
        if (!properties.isEnabled()) {
            return Mono.empty();
        }

        return Mono.defer(() -> claimer.claimPendingEvent(
                        eventId, Instant.now(), properties.getInstanceId()))
                .flatMap(this::publishClaimed);
    }

    private Mono<Void> publishClaimed(OutboxEvent event) {
        return Mono.defer(() -> publisher.publish(event))
                .then(Mono.defer(() -> statusUpdater.markPublished(event.eventId())))
                .doOnSuccess(ignored -> log.info(
                        "Published outbox event eventId={} eventType={} aggregateId={}",
                        event.eventId(), event.eventType(), event.aggregateId()
                ))
                .doOnSuccess(ignored -> {
                    observability.recordOutboxPublished(event.eventType());
                    observability.recordOutboxLag(event.eventType(), event.createdAt(), Instant.now());
                })
                .onErrorResume(error -> {
                    observability.recordOutboxPublishFailure(event.eventType());
                    var decision = retryPolicy.decide(event.retryCount(), Instant.now());
                    return statusUpdater.markFailure(event.eventId(), decision, error.getMessage());
                });
    }
}
