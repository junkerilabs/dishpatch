package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.Plan;
import dev.manish.dishpatch.platform.domain.PlanErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.Currency;

/** The bodies of the plan endpoints. */
final class PlanRequests {

  private PlanRequests() {}

  /**
   * A new plan.
   *
   * @param code the fixed name, such as {@code starter}
   * @param terms its name, price and trial
   * @param waivesDishpatchFee whether locations on it pay no Dishpatch fee while it is paid for; it
   *     can't be changed later, and left out it is false
   */
  record NewPlanRequest(
      @NotNull @Pattern(regexp = "[a-z0-9]([a-z0-9-]{0,38}[a-z0-9])?") String code,
      @NotNull @Valid TermsRequest terms,
      Boolean waivesDishpatchFee) {}

  /**
   * A plan's new terms and whether it is offered.
   *
   * @param terms its name, price and trial
   * @param active whether operators may put locations on it
   */
  record PlanUpdateRequest(@NotNull @Valid TermsRequest terms, @NotNull Boolean active) {}

  /**
   * A plan's name, price and trial.
   *
   * @param name the name people read
   * @param price the price per location and billing period
   * @param currency the ISO 4217 code
   * @param trialDays how long a new location's free trial lasts
   */
  record TermsRequest(
      @NotBlank @Size(max = 80) String name,
      @Schema(type = "string", example = "49.00")
          @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal price,
      @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
      @PositiveOrZero @Max(365) int trialDays) {

    Plan.Terms toTerms() {
      try {
        return new Plan.Terms(name, price, Currency.getInstance(currency), trialDays);
      } catch (IllegalArgumentException e) {
        throw new DomainException(PlanErrorCode.INVALID_PLAN, e.getMessage());
      }
    }
  }
}
