package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.repository.Repositories.UsageRecordRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

/** Usage-metering edges: key validation, tenant-scoped dedup, overflow. */
@DataJpaTest
@Import({UsageMeteringService.class})
class UsageMeteringEdgeCasesTest {

  @Autowired UsageRecordRepository records;
  @Autowired UsageMeteringService metering;

  @Test
  void nullOrBlankIdempotencyKeyIsRejected() {
    UUID tenantId = UUID.randomUUID();
    UUID subId = UUID.randomUUID();
    assertThrows(
        IllegalArgumentException.class,
        () -> metering.record(tenantId, subId, "api_calls", 10, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> metering.record(tenantId, subId, "api_calls", 10, "  "));
    assertEquals(0, records.count());
  }

  @Test
  void blankMetricIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> metering.record(UUID.randomUUID(), UUID.randomUUID(), " ", 10, "key-1"));
  }

  @Test
  void negativeQuantityIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> metering.record(UUID.randomUUID(), UUID.randomUUID(), "api_calls", -1, "key-1"));
  }

  @Test
  void zeroQuantityIsAccepted() {
    assertTrue(metering.record(UUID.randomUUID(), UUID.randomUUID(), "api_calls", 0, "key-0"));
  }

  @Test
  void duplicateKeySameTenantIsIgnored() {
    UUID tenantId = UUID.randomUUID();
    UUID subId = UUID.randomUUID();
    assertTrue(metering.record(tenantId, subId, "api_calls", 10, "key-dup"));
    assertFalse(metering.record(tenantId, subId, "api_calls", 10, "key-dup"));
    assertEquals(10, metering.total(tenantId, subId, "api_calls"));
  }

  @Test
  void sameKeyDifferentTenantIsIndependent() {
    UUID subA = UUID.randomUUID();
    UUID subB = UUID.randomUUID();
    assertTrue(metering.record(UUID.randomUUID(), subA, "api_calls", 10, "key-shared"));
    assertTrue(metering.record(UUID.randomUUID(), subB, "api_calls", 20, "key-shared"));
  }

  @Test
  void totalForUnknownSubscriptionIsZero() {
    assertEquals(0, metering.total(UUID.randomUUID(), UUID.randomUUID(), "api_calls"));
  }

  @Test
  void meteredChargeOverflowThrows() {
    assertThrows(
        ArithmeticException.class,
        () -> UsageMeteringService.meteredChargeCents(Long.MAX_VALUE, 2));
    assertEquals(3000, UsageMeteringService.meteredChargeCents(1500, 2));
  }
}
