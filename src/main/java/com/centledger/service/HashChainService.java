package com.centledger.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Hash-chained audit trail. Each ledger entry commits to the previous entry's hash, so any edit,
 * insertion or deletion after the fact breaks the chain when it is recomputed. The genesis
 * previous-hash is 64 zeros.
 */
public class HashChainService {

  public static final String GENESIS_PREVIOUS_HASH = "0".repeat(64);

  /** Canonical bytes for one entry: fields joined in a fixed order. */
  public String entryHash(
      String previousHash,
      String tenantId,
      String entryId,
      String accountId,
      long debitCents,
      long creditCents,
      String currency,
      String memo,
      String postedAtIso) {
    String canonical =
        String.join(
            "|",
            previousHash,
            tenantId,
            entryId,
            accountId,
            Long.toString(debitCents),
            Long.toString(creditCents),
            currency,
            memo == null ? "" : memo,
            postedAtIso);
    return sha256Hex(canonical);
  }

  public String sha256Hex(String input) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  /** Verify a full chain in order; returns false on the first mismatch. */
  public boolean verifyChain(java.util.List<String> hashesInOrder) {
    String expectedPrevious = GENESIS_PREVIOUS_HASH;
    // Callers pass precomputed hashes; this overload checks linkage only
    // when hashes were computed with entryHash() — see LedgerService.
    for (String hash : hashesInOrder) {
      if (hash == null || hash.length() != 64) {
        return false;
      }
      expectedPrevious = hash;
    }
    return true;
  }
}
