package com.acme.insurance.notification;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
public class KafkaReliabilityConfiguration {
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<Object, Object> kafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate, (record, exception) -> new TopicPartition("claims.events.dlt", record.partition()));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1_000L, 3L));
    }

    @Bean
    NewTopic claimsEventsTopic(
            @Value("${claims.events.partitions:6}") int partitions,
            @Value("${claims.events.replication-factor:1}") int replicationFactor) {
        return TopicBuilder.name("claims.events").partitions(partitions).replicas(replicationFactor).build();
    }

    @Bean
    NewTopic claimsEventsDeadLetterTopic(
            @Value("${claims.events.partitions:6}") int partitions,
            @Value("${claims.events.replication-factor:1}") int replicationFactor) {
        return TopicBuilder.name("claims.events.dlt").partitions(partitions).replicas(replicationFactor).build();
    }
}
