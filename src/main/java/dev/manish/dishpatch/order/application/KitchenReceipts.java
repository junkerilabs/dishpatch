package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.KitchenLinks;
import dev.manish.dishpatch.order.infrastructure.KitchenReceiptRows;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a kitchen has, where a program brings it the orders (KAN-462), such as the one beside a till
 * that is not ours. Tills warn about an order that the program did not confirm.
 */
@Service
public class KitchenReceipts {

  private final KitchenReceiptRows rows;
  private final KitchenLinks links;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param rows notes it on the orders
   * @param links notes that the program is running
   * @param clock when it does
   */
  public KitchenReceipts(KitchenReceiptRows rows, KitchenLinks links, Clock clock) {
    this.rows = rows;
    this.links = links;
    this.clock = clock;
  }

  /**
   * Notes that the program is running, and which orders are in the kitchen.
   *
   * @param locationId the location
   * @param deviceId the program
   * @param receipts the orders; none when nothing is new
   */
  @Transactional
  public void confirm(UUID locationId, UUID deviceId, List<Receipt> receipts) {
    links.heardFrom(deviceId);
    Instant now = clock.instant();
    receipts.forEach(
        receipt -> rows.received(locationId, receipt.orderId(), receipt.changedAt(), now));
  }

  /**
   * Notes that the program no longer brings orders to the kitchen.
   *
   * @param deviceId the program
   */
  public void stop(UUID deviceId) {
    links.stopped(deviceId);
  }

  /**
   * An order that the kitchen has.
   *
   * @param orderId the order
   * @param changedAt when staff had last changed it, as the kitchen has it; empty when never
   */
  public record Receipt(UUID orderId, Optional<Instant> changedAt) {}
}
