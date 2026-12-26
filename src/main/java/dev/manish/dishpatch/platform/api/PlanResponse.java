package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.Plan;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * A plan as operators see it.
 *
 * @param id the plan's id
 * @param code its fixed name
 * @param name the name people read
 * @param price the price per location and billing period
 * @param currency the ISO 4217 code
 * @param trialDays how long a new location's free trial lasts
 * @param active whether operators may put locations on it
 * @param waivesDishpatchFee whether locations on it pay no Dishpatch fee while it is paid for
 */
@Schema(name = "Plan")
record PlanResponse(
    UUID id,
    String code,
    String name,
    @Schema(type = "string", example = "49.00") BigDecimal price,
    String currency,
    int trialDays,
    boolean active,
    boolean waivesDishpatchFee) {

  static PlanResponse of(Plan plan) {
    Plan.Terms terms = plan.getTerms();
    return new PlanResponse(
        plan.getId(),
        plan.getCode(),
        terms.name(),
        terms.price(),
        terms.currency().getCurrencyCode(),
        terms.trialDays(),
        plan.isActive(),
        plan.waivesDishpatchFee());
  }
}
