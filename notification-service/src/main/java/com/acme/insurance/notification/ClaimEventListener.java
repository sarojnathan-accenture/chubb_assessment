package com.acme.insurance.notification;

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
        log.info("Notification event received eventId={} eventType={} claimReference={} status={} correlationId={}",
                event.eventId(), event.eventType(), event.claimReference(),
                event.status(), event.correlationId());
        // Add an idempotent email/SMS provider adapter here; never log claimant contact details.
    }
}
