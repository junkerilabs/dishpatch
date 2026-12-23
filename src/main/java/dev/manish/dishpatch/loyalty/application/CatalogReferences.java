package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyTierRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

/**
 * The checks rewards and campaigns share: the tier and locations a change names must exist, an item
 * the database refuses is reported as unknown, and a name search escapes its wildcards.
 *
 * <p>Items belong to the menu module, which loyalty may not call (ADR 0002), so the foreign key to
 * {@code menu_items} is the check that an item exists in the tenant.
 */
@Component
class CatalogReferences {

  private final LoyaltyTierRepository tiers;
  private final Locations locations;

  /**
   * Creates the checks.
   *
   * @param tiers reads tiers
   * @param locations tells whether a location exists
   */
  CatalogReferences(LoyaltyTierRepository tiers, Locations locations) {
    this.tiers = tiers;
    this.locations = locations;
  }

  /**
   * Checks that every location exists and is not archived.
   *
   * @param locationIds the locations
   * @throws DomainException {@code LOYALTY_LOCATION_UNKNOWN} when one does not
   */
  void requireLocations(Set<UUID> locationIds) {
    if (!locationIds.stream().allMatch(locations::isActive)) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_LOCATION_UNKNOWN, "One of those locations doesn't exist.");
    }
  }

  /**
   * Checks that a minimum tier a change names exists, is switched on and is not archived. A tier
   * that is off is refused too: no member can reach it, so a rule gated on it would match nobody.
   *
   * @param tierId the tier, or {@code null} for none
   * @throws DomainException {@code LOYALTY_TIER_UNKNOWN} when it does not, or is off or archived
   */
  void requireTier(UUID tierId) {
    // Locked, so a tier being switched off or archived at the same moment waits for this save and
    // then sees the new reference (KAN-263).
    if (tierId != null
        && tiers
            .findLockedById(tierId)
            .filter(tier -> !tier.isArchived() && tier.isActive())
            .isEmpty()) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_TIER_UNKNOWN, "That tier doesn't exist or is switched off.");
    }
  }

  /**
   * Turns the database's refusal of an item that does not exist into a clear answer.
   *
   * @param error the refusal from saving
   * @param itemConstraint the foreign key from the table to {@code menu_items}
   * @return the answer to throw, or the error itself when it is about something else
   */
  RuntimeException unknownItem(DataIntegrityViolationException error, String itemConstraint) {
    if (error.getCause() instanceof ConstraintViolationException violation
        && itemConstraint.equals(violation.getConstraintName())) {
      return new DomainException(
          LoyaltyErrorCode.LOYALTY_MENU_ITEM_UNKNOWN, "One of those menu items doesn't exist.");
    }
    return error;
  }

  /**
   * A {@code LIKE} pattern that finds names containing the search, with {@code %}, {@code _} and
   * {@code \} matched as themselves (legacy let them act as wildcards).
   *
   * @param search what to look for, or {@code null} for every name
   * @return the pattern for the lower-case name
   */
  static String containing(String search) {
    if (search == null || search.isBlank()) {
      return "%";
    }
    String escaped =
        search
            .strip()
            .toLowerCase(Locale.ROOT)
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_");
    return "%%%s%%".formatted(escaped);
  }
}
