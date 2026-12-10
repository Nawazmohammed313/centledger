package com.centledger.service;

import com.centledger.model.UsageRecord;
import com.centledger.repository.Repositories.UsageRecordRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Metered usage: record events idempotently and aggregate them for invoicing. The client-supplied
 * idempotency key means a retried delivery is stored once. Aggregation is a plain sum — the invoice
 * total is quantity * unit price, computed in cents at invoice time.
 */
@Service
public class UsageMeteringService {

  private final UsageRecordRepository records;

  public UsageMeteringService(UsageRecordRepository records) {
    this.records = records;
  }

  @Transactional
  public boolean record(
      UUID tenantId, UUID subscriptionId, String metric, long quantity, String idempotencyKey) {
    if (tenantId == null || subscriptionId == null) {
      throw new IllegalArgumentException("tenantId and subscriptionId must not be null");
    }
    if (metric == null || metric.isBlank()) {
      throw new IllegalArgumentException("metric must not be blank");
    }
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      // Without a key a retry cannot be deduped; reject instead of
      // storing an undedupable row (the DB column is NOT NULL, so this
      // would otherwise fail at flush time, after the caller thought
      // the record had landed).
      throw new IllegalArgumentException("idempotencyKey must not be blank");
    }
    if (records.existsByTenantIdAndIdempotencyKey(tenantId, idempotencyKey)) {
      return false; // duplicate delivery — already stored
    }
    records.save(new UsageRecord(tenantId, subscriptionId, metric, quantity, idempotencyKey));
    return true;
  }

  @Transactional(readOnly = true)
  public long total(UUID tenantId, UUID subscriptionId, String metric) {
    return records.totalQuantity(tenantId, subscriptionId, metric);
  }

  /** Metered charge in cents for a period: quantity * unit price (cents). */
  public static long meteredChargeCents(long quantity, long unitPriceCents) {
    return Math.multiplyExact(quantity, unitPriceCents);
  }
}
