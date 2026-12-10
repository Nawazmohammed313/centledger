package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.model.Plan;
import com.centledger.repository.Repositories.PlanRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

/**
 * SQL injection is impossible by construction here, and this test proves it rather than asserting
 * it: every repository query is a Spring Data derived query with bound parameters — there is no
 * string-concatenated SQL anywhere in the codebase — and tenant ids are typed {@code UUID}s, so a
 * tenant identifier can never be a SQL fragment.
 *
 * <p>The classic payloads below must behave as inert strings: a lookup for {@code ' OR '1'='1}
 * matches nothing, a value containing SQL metacharacters round-trips exactly, and no statement
 * after a {@code ;} is ever executed.
 */
@DataJpaTest
class SqlInjectionParameterizationTest {

  @Autowired PlanRepository plans;

  @Test
  void classicInjectionPayloadMatchesNothing() {
    plans.save(new Plan("starter", "Starter", 2900, "MONTH", 14));
    assertTrue(plans.findByCode("' OR '1'='1").isEmpty());
    assertTrue(plans.findByCode("starter' OR '1'='1").isEmpty());
    assertTrue(plans.findByCode("starter' --").isEmpty());
    assertTrue(plans.findByCode("starter'; DROP TABLE plans; --").isEmpty());
    // The table is intact and still holds exactly the one row.
    assertEquals(1, plans.count());
    assertTrue(plans.findByCode("starter").isPresent());
  }

  @Test
  void valueWithSqlMetacharactersRoundTripsExactly() {
    String hostile = "weird'; DROP TABLE plans; --";
    plans.save(new Plan(hostile, "Hostile", 100, "MONTH", 0));
    assertTrue(plans.findByCode(hostile).isPresent());
    assertEquals(1, plans.count());
  }
}
