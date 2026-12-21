package dev.manish.dishpatch.loyalty.application;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Where a page of ledger rows ended: the last row's time and id. Every ledger list, a member's own
 * history and the staff lists alike, is read newest first by these two, so the next page starts
 * right after it.
 *
 * @param createdAt when the row was written
 * @param id the row
 */
public record LedgerPosition(Instant createdAt, UUID id) {

  /** Checks the parts. */
  public LedgerPosition {
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(id, "id");
  }
}
