package dev.manish.dishpatch.location.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.location.api.LocationRequests.WindowRequest;
import dev.manish.dishpatch.location.domain.CateringRules;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * What a location accepts as a catering order (KAN-302).
 *
 * @param enabled whether it takes catering orders; needs hours
 * @param hours when it hands catering orders over, up to 21 windows a week in local time
 * @param minNoticeDays how many days before its date an order must be placed; 0 for the same day
 * @param daysAhead how many days ahead an order may be placed
 * @param preparationMinutes how long before its time the kitchen starts an order and its ticket
 *     prints
 * @param minOrderAmount the smallest food subtotal
 * @param maxOrderAmount the largest food subtotal; left out, no limit
 * @param maxOrdersPerDay the most orders for one date; left out, no limit
 */
@Schema(name = "CateringSettingsRequest")
record CateringRequest(
    @NotNull Boolean enabled,
    @NotNull @Size(max = 21) List<@NotNull @Valid WindowRequest> hours,
    @NotNull @Min(0) @Max(60) Integer minNoticeDays,
    @NotNull @Min(0) @Max(365) Integer daysAhead,
    @NotNull @Min(1) @Max(1440) Integer preparationMinutes,
    @NotNull @DecimalMin("0") @Digits(integer = 10, fraction = 2) @Schema(type = "string")
        BigDecimal minOrderAmount,
    @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) @Schema(type = "string")
        BigDecimal maxOrderAmount,
    @Min(1) @Max(1000) Integer maxOrdersPerDay) {

  /** Catering needs times to hand orders over. */
  @JsonIgnore
  @jakarta.validation.constraints.AssertTrue(
      message = "turning catering on needs at least one window of hours")
  public boolean isReadyWhenEnabled() {
    return enabled == null || !enabled || hours == null || !hours.isEmpty();
  }

  /** There is at least one date that is neither too soon nor too far ahead. */
  @JsonIgnore
  @jakarta.validation.constraints.AssertTrue(
      message = "minNoticeDays must not be above daysAhead, or no date is left")
  public boolean isNoticeWithinDaysAhead() {
    return minNoticeDays == null || daysAhead == null || minNoticeDays <= daysAhead;
  }

  /** The smallest order is no larger than the largest. */
  @JsonIgnore
  @jakarta.validation.constraints.AssertTrue(
      message = "minOrderAmount must not be above maxOrderAmount")
  public boolean isAmountRangeInOrder() {
    return minOrderAmount == null
        || maxOrderAmount == null
        || minOrderAmount.compareTo(maxOrderAmount) <= 0;
  }

  CateringRules rules() {
    return new CateringRules(
        enabled,
        minNoticeDays,
        daysAhead,
        preparationMinutes,
        minOrderAmount.setScale(2, RoundingMode.UNNECESSARY),
        maxOrderAmount == null ? null : maxOrderAmount.setScale(2, RoundingMode.UNNECESSARY),
        maxOrdersPerDay);
  }
}
