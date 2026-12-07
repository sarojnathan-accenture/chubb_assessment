package com.acme.insurance.claims.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfiguration {
    @Bean
    NewTopic claimsEventsTopic(
            @Value("${claims.events.partitions:6}") int partitions,
            @Value("${claims.events.replication-factor:1}") int replicationFactor) {
        return TopicBuilder.name("claims.events")
                .partitions(partitions)
                .replicas(replicationFactor)
                .build();
    }

    @Bean
    NewTopic claimsEventsDeadLetterTopic(
            @Value("${claims.events.partitions:6}") int partitions,
            @Value("${claims.events.replication-factor:1}") int replicationFactor) {
        return TopicBuilder.name("claims.events.dlt")
                .partitions(partitions)
                .replicas(replicationFactor)
                .build();
    }
}
