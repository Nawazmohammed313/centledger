package com.centledger.config;

import com.centledger.service.HashChainService;
import com.centledger.service.ProrationService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Stateless domain services with no Spring dependencies of their own. */
@Configuration
public class AppConfig {

  @Bean
  public ProrationService prorationService() {
    return new ProrationService();
  }

  @Bean
  public HashChainService hashChainService() {
    return new HashChainService();
  }
}
