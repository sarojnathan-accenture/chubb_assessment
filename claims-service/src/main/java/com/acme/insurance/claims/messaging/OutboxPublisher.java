package com.acme.insurance.claims.messaging;

import com.acme.insurance.events.ClaimEvent;
import tools.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, ClaimEvent> kafka;
    private final ObjectMapper objectMapper;
    private final String topic;
    private final int batchSize;

    public OutboxPublisher(
            JdbcTemplate jdbc,
            KafkaTemplate<String, ClaimEvent> kafka,
            ObjectMapper objectMapper,
            @Value("${claims.events.topic}") String topic,
            @Value("${claims.events.batch-size:50}") int batchSize) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
        this.topic = topic;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${claims.events.poll-delay:1000}")
    public void publishPendingEvents() {
        List<OutboxRow> rows = jdbc.query("""
                WITH ready AS (
                    SELECT event_id
                    FROM claims.outbox_events
                    WHERE published_at IS NULL AND next_attempt_at <= now()
                    ORDER BY occurred_at
                    FOR UPDATE SKIP LOCKED
                    LIMIT ?
                )
                UPDATE claims.outbox_events o
                SET attempts = o.attempts + 1,
                    next_attempt_at = now() + interval '60 seconds'
                FROM ready
                WHERE o.event_id = ready.event_id
                RETURNING o.event_id, o.event_type, o.aggregate_id, o.payload, o.attempts
                """, OutboxPublisher::mapRow, batchSize);

        for (OutboxRow row : rows) {
            publish(row);
        }
    }

    private void publish(OutboxRow row) {
        try {
            ClaimEvent event = objectMapper.readValue(row.payload(), ClaimEvent.class);
            kafka.send(topic, event.claimId().toString(), event)
                    .get(Duration.ofSeconds(10).toMillis(), TimeUnit.MILLISECONDS);
            jdbc.update("""
                    UPDATE claims.outbox_events
                    SET published_at = now(), last_error_code = NULL
                    WHERE event_id = ? AND published_at IS NULL
                    """, row.eventId());
            log.info("Published event eventId={} eventType={} claimId={}",
                    row.eventId(), row.eventType(), row.aggregateId());
        } catch (Exception ex) {
            jdbc.update("""
                    UPDATE claims.outbox_events
                    SET next_attempt_at = now() + make_interval(secs => LEAST(POWER(2, attempts)::integer, 3600)),
                        last_error_code = ?
                    WHERE event_id = ? AND published_at IS NULL
                    """, ex.getClass().getSimpleName(), row.eventId());
            log.error("Event publish failed eventId={} eventType={} attempt={}",
                    row.eventId(), row.eventType(), row.attempts(), ex);
        }
    }

    private static OutboxRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        try {
            return new OutboxRow(
                    rs.getObject("event_id", UUID.class),
                    rs.getString("event_type"),
                    rs.getObject("aggregate_id", UUID.class),
                    rs.getString("payload"),
                    rs.getInt("attempts"));
        } catch (RuntimeException ex) {
            throw new SQLException("Unable to read outbox event payload", ex);
        }
    }

    private record OutboxRow(UUID eventId, String eventType, UUID aggregateId,
                             String payload, int attempts) {
    }
}
