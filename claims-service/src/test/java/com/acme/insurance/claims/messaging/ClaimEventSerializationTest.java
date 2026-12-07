package com.acme.insurance.claims.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.acme.insurance.events.ClaimEvent;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

class ClaimEventSerializationTest {
    @Test
    void kafkaEventRoundTripsWithInstantAndIdentifiers() {
        ClaimEvent event = new ClaimEvent(1, UUID.randomUUID(), "ClaimSubmitted",
                UUID.randomUUID(), "CLM-0123456789ABCDEF", "SUBMITTED",
                UUID.randomUUID(), null, UUID.randomUUID(), Instant.parse("2026-12-06T12:00:00Z"));
        JacksonJsonSerializer<ClaimEvent> serializer = new JacksonJsonSerializer<>();
        JacksonJsonDeserializer<ClaimEvent> deserializer = new JacksonJsonDeserializer<>(ClaimEvent.class);
        deserializer.addTrustedPackages("com.acme.insurance.events");

        ClaimEvent received = deserializer.deserialize(
                "claims.events", serializer.serialize("claims.events", event));

        assertEquals(event, received);
    }
}
