package com.centledger;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * centledger — multi-tenant SaaS billing ledger. Original code; synthetic data only. See README.md
 * for attribution.
 */
@SpringBootApplication
@EnableKafka
@EnableScheduling
public class CentledgerApplication {
  public static void main(String[] args) {
    SpringApplication.run(CentledgerApplication.class, args);
  }
}
