package com.centledger.service;

import com.centledger.model.OutboxEvent;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * Kafka publish behind a circuit breaker (ADR-0009, reliability).
 *
 * <p>Used by the outbox relay. The retry (exponential backoff with jitter, see {@code
 * resilience4j.retry} in {@code application.yml}) absorbs transient broker blips; the circuit
 * breaker stops the relay hammering a dead broker — once open, calls fail fast via {@link
 * #publishFallback} and the outbox rows simply wait, which is the safe state: the data is durable
 * in Postgres and publishes when Kafka returns. The fallback returns {@code false}, never throws,
 * so the relay records a failed attempt and moves on to the next row instead of dying on one failed
 * publish.
 */
@Service
public class OutboxKafkaPublisher {

  private static final Logger log = LoggerFactory.getLogger(OutboxKafkaPublisher.class);

  private final KafkaTemplate<String, String> kafka;

  public OutboxKafkaPublisher(KafkaTemplate<String, String> kafka) {
    this.kafka = kafka;
  }

  @CircuitBreaker(name = "kafka-publish", fallbackMethod = "publishFallback")
  @Retry(name = "kafka-publish")
  public boolean publish(OutboxEvent event) {
    try {
      kafka
          .send(event.getTopic(), event.getPartitionKey(), event.getPayload())
          .get(10, TimeUnit.SECONDS);
      return true;
    } catch (Exception e) {
      throw new IllegalStateException("kafka publish failed for topic " + event.getTopic(), e);
    }
  }

  @SuppressWarnings("unused")
  boolean publishFallback(OutboxEvent event, Throwable t) {
    log.warn(
        "Circuit breaker open for kafka-publish (topic={}); event {} stays in outbox",
        event.getTopic(),
        event.getEventId());
    return false;
  }
}
