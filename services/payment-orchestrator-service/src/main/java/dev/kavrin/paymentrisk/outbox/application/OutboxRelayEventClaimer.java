package dev.kavrin.paymentrisk.outbox.application;

import dev.kavrin.paymentrisk.outbox.domain.OutboxEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;

public interface OutboxRelayEventClaimer {

    Flux<OutboxEvent> claimRelayCandidates(OutboxRelayQuery query, String relayInstanceId);

    Mono<OutboxEvent> claimPendingEvent(String eventId, Instant now, String relayInstanceId);
}
