package com.centledger.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Topic definitions. Schemas and contracts: docs/event-contracts.md */
@Configuration
public class KafkaConfig {

  @Bean
  NewTopic subscriptionEvents() {
    return TopicBuilder.name("centledger.subscription-events.v1").partitions(3).replicas(1).build();
  }

  @Bean
  NewTopic ledgerPostings() {
    return TopicBuilder.name("centledger.ledger-postings.v1").partitions(3).replicas(1).build();
  }

  @Bean
  NewTopic invoiceEvents() {
    return TopicBuilder.name("centledger.invoice-events.v1").partitions(3).replicas(1).build();
  }

  @Bean
  NewTopic deadLetter() {
    return TopicBuilder.name("centledger.dlq.v1").partitions(1).replicas(1).build();
  }
}
