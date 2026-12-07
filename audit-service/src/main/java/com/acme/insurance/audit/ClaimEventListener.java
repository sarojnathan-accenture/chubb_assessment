package com.acme.insurance.audit;

import com.acme.insurance.events.ClaimEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class ClaimEventListener {
    private static final Logger log = LoggerFactory.getLogger(ClaimEventListener.class);

    @KafkaListener(topics = "${claims.events.topic}", groupId = "${spring.kafka.consumer.group-id}")
    public void onClaimEvent(ClaimEvent event) {
        log.info("Claim audit event consumed eventId={} eventType={} claimId={} status={} occurredAt={} correlationId={}",
                event.eventId(), event.eventType(), event.claimId(),
                event.status(), event.occurredAt(), event.correlationId());
        // The authoritative audit row is committed by claims-service with the claim transaction.
    }
}
