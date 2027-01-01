package dev.manish.dishpatch.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * How an order that a till took without a connection reached the backend (KAN-382). The order keeps
 * the prices the guest was told, so both totals are kept beside it.
 *
 * @param tillOrderId the till's own id of the order, which takes it once however often it is sent
 * @param number the number the till gave it, which the guest was told
 * @param receivedAt when it arrived
 * @param tillTotal what the till showed
 * @param menuTotal what the menu asked for the same things when it arrived
 * @param priceDiffers whether a manager should look at the price
 */
@Embeddable
public record TakenOffline(
    @Column(name = "till_order_id", updatable = false) UUID tillOrderId,
    @Column(name = "till_number", updatable = false) String number,
    @Column(name = "received_at", updatable = false) Instant receivedAt,
    @Column(name = "till_total", updatable = false) BigDecimal tillTotal,
    @Column(name = "menu_total", updatable = false) BigDecimal menuTotal,
    @Column(name = "price_differs", updatable = false) Boolean priceDiffers) {

  /** Checks the parts are present. */
  public TakenOffline {
    Objects.requireNonNull(tillOrderId, "tillOrderId");
    Objects.requireNonNull(number, "number");
    Objects.requireNonNull(receivedAt, "receivedAt");
    Objects.requireNonNull(tillTotal, "tillTotal");
    Objects.requireNonNull(menuTotal, "menuTotal");
    Objects.requireNonNull(priceDiffers, "priceDiffers");
  }
}
