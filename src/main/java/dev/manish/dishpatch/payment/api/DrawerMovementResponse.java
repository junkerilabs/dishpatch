package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.DrawerMovementKind;
import dev.manish.dishpatch.payment.DrawerReport;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Cash moved in a till's drawer without a sale.
 *
 * @param id the movement
 * @param kind in, out or neither
 * @param amount how much; zero for neither
 * @param currency the ISO 4217 code of the amount
 * @param reason why
 * @param madeBy the staff member
 * @param approvedBy the manager or owner who approved it; absent when none was asked
 * @param at when
 */
public record DrawerMovementResponse(
    UUID id,
    DrawerMovementKind kind,
    BigDecimal amount,
    String currency,
    String reason,
    UUID madeBy,
    UUID approvedBy,
    Instant at) {

  static DrawerMovementResponse of(DrawerReport.Movement movement) {
    return new DrawerMovementResponse(
        movement.id(),
        movement.kind(),
        movement.amount().amount(),
        movement.amount().currency().getCurrencyCode(),
        movement.reason(),
        movement.madeBy(),
        movement.approvedBy().orElse(null),
        movement.at());
  }
}
