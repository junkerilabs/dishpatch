package dev.manish.dishpatch.platform.application;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.Period;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How long records stay in the live tables before the nightly job archives them (KAN-188). Each
 * kind is off until its period is set.
 *
 * @param ordersAfter orders placed longer ago than this are archived, such as {@code 7y}; at least
 *     4 years, as long as sales tax offices ask for; {@code null} archives none
 * @param auditEventsAfter the same for restaurants' audit logs; at least 1 year
 * @param integrationEventsAfter the same for finished provider events; at least 1 year
 * @param anonymizeOrders whether archived orders lose who ordered and where it went, for good
 * @param restoredFor how long a restored record stays in the live tables before it is archived
 *     again
 */
@Validated
@ConfigurationProperties("dishpatch.archive")
public record RecordArchiveProperties(
    Period ordersAfter,
    Period auditEventsAfter,
    Period integrationEventsAfter,
    @DefaultValue("false") boolean anonymizeOrders,
    @NotNull @DurationMin(days = 1) @DefaultValue("30d") Duration restoredFor) {

  /**
   * Refuses a period too short to be meant, so a mistyped value stops the start and moves nothing.
   *
   * @param ordersAfter how long orders stay
   * @param auditEventsAfter how long audit events stay
   * @param integrationEventsAfter how long provider events stay
   * @param anonymizeOrders whether archived orders lose their personal details
   * @param restoredFor how long a restored record stays
   */
  public RecordArchiveProperties {
    requireYears(ordersAfter, 4, "orders-after");
    requireYears(auditEventsAfter, 1, "audit-events-after");
    requireYears(integrationEventsAfter, 1, "integration-events-after");
  }

  // Days don't count: 1460d is four years only when none of them is a leap year.
  private static void requireYears(Period keep, int years, String setting) {
    if (keep != null && keep.toTotalMonths() < years * 12L) {
      throw new IllegalArgumentException(
          "dishpatch.archive.%s must be at least %dy, in years or months, or empty; got %s"
              .formatted(setting, years, keep));
    }
  }
}
