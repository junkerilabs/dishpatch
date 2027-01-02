package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.StaffDirectory;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.RemovedOfflineOrder;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.RemovedOfflineOrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps what tills report about orders that they took without a connection and that were never
 * taken in, so that the cash of such an order is on the day's report and in the audit log.
 */
@Service
public class RemovedOfflineOrders {

  private final RemovedOfflineOrderRepository removed;
  private final OrderRepository orders;
  private final LocationProfiles locations;
  private final StaffDirectory people;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param removed keeps the reports
   * @param orders knows an order that arrived after all
   * @param locations the location's currency
   * @param people who works at the location
   * @param events publishes the audit event
   */
  RemovedOfflineOrders(
      RemovedOfflineOrderRepository removed,
      OrderRepository orders,
      LocationProfiles locations,
      StaffDirectory people,
      ApplicationEventPublisher events) {
    this.removed = removed;
    this.orders = orders;
    this.locations = locations;
    this.people = people;
    this.events = events;
  }

  /**
   * Keeps one report. The same one sent again changes nothing, and neither does one about an order
   * that arrived after all: its cash is on the order.
   *
   * @param locationId the location
   * @param report what the till says
   * @param staff who sends it, at a paired till
   * @throws DomainException with {@link OrderErrorCode#OFFLINE_ORDER_NOT_AT_TILL}, {@link
   *     OrderErrorCode#OFFLINE_ORDER_IN_USE} while another request saves the same report, or {@link
   *     PlatformErrorCode#VALIDATION_FAILED} when whoever removed it doesn't work there
   */
  @Transactional
  public void report(UUID locationId, RemovedOfflineOrder.Report report, StaffMember staff) {
    UUID till =
        staff
            .till()
            .orElseThrow(() ->
                new DomainException(
                    OrderErrorCode.OFFLINE_ORDER_NOT_AT_TILL,
                    "An order made without a connection is reported by the paired till that made"
                        + " it."));
    if (removed.existsByTillOrderId(report.tillOrderId())
        || orders
            .findByLocationIdAndTakenOfflineTillOrderId(locationId, report.tillOrderId())
            .isPresent()) {
      return;
    }
    if (people.find(locationId, report.removedBy()).isEmpty()) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "removedBy works at no such location.");
    }
    RemovedOfflineOrder order =
        new RemovedOfflineOrder(
            locationId, till, locations.find(locationId).orElseThrow().currency(), report);
    UniqueConstraints.save(
        () -> removed.saveAndFlush(order),
        "uq_removed_offline_orders_tenant_id_till_order_id",
        () ->
            new DomainException(
                OrderErrorCode.OFFLINE_ORDER_IN_USE,
                "Another request is saving this report. Send it again."));
    events.publishEvent(
        new AuditEvent(
                "OFFLINE_ORDER_REMOVED",
                AuditEvent.Outcome.SUCCESS,
                report.removedBy(),
                "location",
                locationId.toString())
            .withDetail(
                "%s: %s in cash was taken, and the order was refused: %s"
                    .formatted(
                        order.getNumber(),
                        order.getCashTaken().amount().toPlainString(),
                        order.getRefusal())));
  }
}
