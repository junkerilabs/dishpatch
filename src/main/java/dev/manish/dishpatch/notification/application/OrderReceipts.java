package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Sends a customer their order's confirmation email again when they ask for it (KAN-351). */
@Service
public class OrderReceipts {

  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final OrderConfirmations confirmations;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use case.
   *
   * @param orders reads the order
   * @param locations whether its location sends order emails
   * @param confirmations schedules the email
   * @param events publishes the audit event
   */
  OrderReceipts(
      OrderLookup orders,
      LocationProfiles locations,
      OrderConfirmations confirmations,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.locations = locations;
    this.confirmations = confirmations;
    this.events = events;
  }

  /**
   * Schedules the email to the address the order was placed with, which nobody can change here. An
   * email that is still waiting to go out stands in for this one.
   *
   * @param orderId the order
   * @param staff who asks and where they work
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#ORDER_NOT_PAID} while its card payment has not arrived, or {@link
   *     NotificationErrorCode#ORDER_EMAILS_OFF}
   */
  @Transactional
  public void resend(UUID orderId, StaffMember staff) {
    OrderView order =
        orders
            .find(orderId)
            .filter(found -> staff.worksAt(found.locationId()))
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order."));
    if (order.payment() == OrderView.Payment.AWAITING_CARD_PAYMENT) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_PAID, "The email goes out once the card payment arrives.");
    }
    if (!locations.find(order.locationId()).map(LocationProfile::sendsOrderEmails).orElse(true)) {
      throw new DomainException(
          NotificationErrorCode.ORDER_EMAILS_OFF, "This location sends no order emails.");
    }
    confirmations.schedule(orderId);
    events.publishEvent(
        new AuditEvent(
            "ORDER_RECEIPT_RESENT",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "order",
            orderId.toString()));
  }
}
