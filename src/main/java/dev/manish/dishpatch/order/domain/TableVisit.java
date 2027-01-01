package dev.manish.dishpatch.order.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What staff see of a table's guests besides their order (KAN-485).
 *
 * @param seatedAt since when they are there
 * @param serverId who serves them; empty only for an order that nobody on a till took
 * @param billedAt when they got the bill; empty until then, and again once it changed
 */
public record TableVisit(Instant seatedAt, Optional<UUID> serverId, Optional<Instant> billedAt) {

  /** Checks the parts are present. */
  public TableVisit {
    Objects.requireNonNull(seatedAt, "seatedAt");
    Objects.requireNonNull(serverId, "serverId");
    Objects.requireNonNull(billedAt, "billedAt");
  }
}
