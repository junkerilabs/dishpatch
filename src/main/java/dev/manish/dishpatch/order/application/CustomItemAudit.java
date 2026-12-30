package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** Records in the audit log who sold something at a name and price of their own. */
@Component
class CustomItemAudit {

  private final ApplicationEventPublisher events;

  /**
   * Creates the audit.
   *
   * @param events publishes the audit event
   */
  CustomItemAudit(ApplicationEventPublisher events) {
    this.events = events;
  }

  /**
   * Records the custom items among some lines; none record nothing.
   *
   * @param orderId the order they are on
   * @param staffId who sold them
   * @param lines the lines
   */
  void sold(UUID orderId, UUID staffId, List<Cart.Line> lines) {
    String sold =
        lines.stream()
            .filter(line -> line.customItem() != null)
            .map(line ->
                "%d x %s at %s"
                    .formatted(
                        line.quantity(),
                        line.customItem().name().strip(),
                        line.customItem().price().toPlainString()))
            .collect(Collectors.joining(", "));
    if (!sold.isEmpty()) {
      events.publishEvent(
          new AuditEvent(
                  "CUSTOM_ITEM_SOLD",
                  AuditEvent.Outcome.SUCCESS,
                  staffId,
                  "order",
                  orderId.toString())
              .withDetail(sold));
    }
  }
}
