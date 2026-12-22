package dev.manish.dishpatch.payment.application;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Who may give money back (KAN-117, KAN-254).
 *
 * @param ownerApprovalAbove the most a manager may refund, in the order's currency, counting the
 *     manager's pending and succeeded refunds on one order and across one UTC day, so splitting a
 *     refund cannot defeat it; above it an owner must ask. It defaults to 50.00 rather than
 *     unlimited, and 0 sends every manager refund to an owner. A per-restaurant setting can replace
 *     it later.
 */
@Validated
@ConfigurationProperties("dishpatch.refunds")
public record RefundProperties(
    @NotNull @PositiveOrZero @DefaultValue("50.00") BigDecimal ownerApprovalAbove) {

  /** The limit that applies when none is configured. */
  public static final BigDecimal DEFAULT_OWNER_APPROVAL_ABOVE = new BigDecimal("50.00");

  /** Applies the safe default when the setting is absent. */
  public RefundProperties {
    if (ownerApprovalAbove == null) {
      ownerApprovalAbove = DEFAULT_OWNER_APPROVAL_ABOVE;
    }
  }
}
