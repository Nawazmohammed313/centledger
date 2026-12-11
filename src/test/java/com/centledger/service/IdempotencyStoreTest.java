package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.model.IdempotencyKey;
import com.centledger.repository.IdempotencyKeyRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

/**
 * DB-backed idempotency (ADR-0013): the unique (scope, key) constraint is the guard, and the saved
 * response is what a retry replays. Written in a VM without Java/Maven — run {@code mvn test}
 * before claiming a green build.
 */
@DataJpaTest
@Import({IdempotencyStore.class})
class IdempotencyStoreTest {

  @Autowired IdempotencyKeyRepository keys;
  @Autowired IdempotencyStore store;

  @Test
  void recordThenFindReturnsTheSavedResponse() {
    store.recordRetained(
        "stripe-webhook", "evt_test_001", null, 200, "{\"outcome\":\"PROCESSED\"}");
    Optional<String> saved = store.savedResponseBody("stripe-webhook", "evt_test_001");
    assertTrue(saved.isPresent());
    assertEquals("{\"outcome\":\"PROCESSED\"}", saved.get());
  }

  @Test
  void secondRecordWithSameScopeAndKeyReturnsTheFirstRow() {
    IdempotencyKey first =
        store.recordRetained(
            "stripe-webhook", "evt_test_002", null, 200, "{\"outcome\":\"PROCESSED\"}");
    IdempotencyKey second =
        store.recordRetained(
            "stripe-webhook", "evt_test_002", null, 200, "{\"outcome\":\"PROCESSED\"}");
    assertEquals(first.getId(), second.getId());
    assertEquals(1, keys.count());
  }

  @Test
  void sameKeyInAnotherScopeIsASeparateRecord() {
    store.recordRetained(
        "stripe-webhook", "evt_test_003", null, 200, "{\"outcome\":\"PROCESSED\"}");
    store.recordRetained("api-post", "evt_test_003", null, 201, "{\"id\":\"abc\"}");
    assertEquals(2, keys.count());
    assertEquals(
        "{\"id\":\"abc\"}", store.savedResponseBody("api-post", "evt_test_003").orElseThrow());
  }

  @Test
  void unknownKeyHasNoSavedResponse() {
    assertTrue(store.savedResponseBody("stripe-webhook", "evt_test_missing").isEmpty());
  }
}
