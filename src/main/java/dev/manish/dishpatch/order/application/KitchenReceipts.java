package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.KitchenLinks;
import dev.manish.dishpatch.order.domain.MissingInKitchen;
import dev.manish.dishpatch.order.infrastructure.KitchenReceiptRows;
import java.time.Clock;
import java.time.Duration;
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

  /** How long the program has to bring an order, as a till gives it. */
  static final Duration PATIENCE = Duration.ofMinutes(1);

  /** The most orders in one answer: a till only says how many there are, and which. */
  static final int MAX_MISSING = 50;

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
    for (Receipt receipt : receipts) {
      rows.received(locationId, receipt.orderId(), receipt.changedAt(), now);
      receipt
          .tillNumber()
          .ifPresent(number -> rows.numbered(locationId, receipt.orderId(), number));
    }
  }

  /**
   * The orders that the kitchen should have had for a minute, and that the program did not confirm.
   *
   * @param locationId the location
   * @return the orders, the oldest first; empty when no program brings them
   */
  @Transactional(readOnly = true)
  public List<MissingInKitchen> missing(UUID locationId) {
    return links
        .since(locationId)
        .map(since -> rows.missing(locationId, since, clock.instant().minus(PATIENCE), MAX_MISSING))
        .orElse(List.of());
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
   * @param tillNumber its number in the program's till; empty when it has none or nobody said
   */
  public record Receipt(UUID orderId, Optional<Instant> changedAt, Optional<String> tillNumber) {}
}
