package dev.manish.dishpatch.platform.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A restaurant that needs an operator (KAN-320).
 *
 * @param id the tenant id
 * @param slug the fixed short name
 * @param name the name people read
 * @param waitingSince when its oldest reason began
 * @param reasons what it waits for, oldest first
 */
public record WaitingRestaurant(
    UUID id, String slug, String name, Instant waitingSince, List<Reason> reasons) {

  /** Copies the reasons. */
  public WaitingRestaurant {
    reasons = List.copyOf(reasons);
  }

  /** Why a restaurant needs an operator. */
  public enum ReasonKind {
    /** A domain was added and its DNS record was not found yet. */
    DOMAIN_NOT_VERIFIED,
    /** An open location cannot be paid out: bank details are missing or not accepted yet. */
    BANK_DETAILS_MISSING
  }

  /**
   * One thing a restaurant waits for.
   *
   * @param kind why
   * @param since when it began: the domain was added, or the location opened or connected its
   *     payment account
   * @param subject the domain or the location's name
   */
  public record Reason(ReasonKind kind, Instant since, String subject) {}
}
