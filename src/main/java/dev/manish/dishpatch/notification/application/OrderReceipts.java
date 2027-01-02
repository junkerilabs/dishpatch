package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.MaskedContact;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mail.MailException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sends a customer their order's confirmation email again when they ask for it (KAN-351), or their
 * receipt to an address they give at the counter (KAN-493).
 */
@Service
public class OrderReceipts {

  private static final Logger LOG = LoggerFactory.getLogger(OrderReceipts.class);

  private final OrderLookup orders;
  private final OrderConfirmations confirmations;
  private final OrderConfirmationMailer mailer;
  private final RecipientLimit recipients;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use case.
   *
   * @param orders reads the order
   * @param confirmations schedules the email
   * @param mailer sends a receipt while staff wait
   * @param recipients caps what one address gets from the counter
   * @param events publishes the audit event
   */
  OrderReceipts(
      OrderLookup orders,
      OrderConfirmations confirmations,
      OrderConfirmationMailer mailer,
      RecipientLimit recipients,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.confirmations = confirmations;
    this.mailer = mailer;
    this.recipients = recipients;
    this.events = events;
  }

  /**
   * Schedules the email to the address the order was placed with, which nobody can change here. One
   * they asked for before that is still waiting to go out stands in for this one. It goes out also
   * where the location's own order emails are off.
   *
   * @param orderId the order
   * @param staff who asks and where they work
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, or {@link
   *     OrderErrorCode#ORDER_NOT_PAID} while its card payment has not arrived
   */
  @Transactional
  public void resend(UUID orderId, StaffMember staff) {
    requireReceipt(orderId, staff);
    confirmations.scheduleReceipt(orderId);
    audit("ORDER_RECEIPT_RESENT", orderId, staff, null);
  }

  /**
   * Sends the receipt now to an address that someone at the counter gives for it (KAN-493). The
   * address is kept nowhere; the audit log has it with most of it hidden. Not in a transaction,
   * because staff wait for the mail server's answer and no connection to the database should.
   *
   * @param orderId the order
   * @param email where it goes
   * @param staff who asks and where they work
   * @throws DomainException as {@link #resend} does, or with {@link
   *     NotificationErrorCode#MAIL_NOT_SENT} when the mail server does not take it
   */
  public void sendTo(UUID orderId, String email, StaffMember staff) {
    requireReceipt(orderId, staff);
    if (!recipients.take(email)) {
      throw new DomainException(
          NotificationErrorCode.MAIL_NOT_SENT,
          "This address got too many emails in the last hour.");
    }
    try {
      mailer.sendReceiptTo(orderId, email);
    } catch (MailException e) {
      LOG.atWarn()
          .setMessage("A receipt was not taken by the mail server")
          .addKeyValue("orderId", orderId)
          .addKeyValue("cause", e.getClass().getSimpleName())
          .log();
      throw new DomainException(
          NotificationErrorCode.MAIL_NOT_SENT, "The mail server did not take the email.");
    }
    audit("ORDER_RECEIPT_SENT", orderId, staff, "To %s".formatted(MaskedContact.email(email)));
  }

  private void requireReceipt(UUID orderId, StaffMember staff) {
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
  }

  private void audit(String action, UUID orderId, StaffMember staff, @Nullable String detail) {
    events.publishEvent(
        new AuditEvent(
                action, AuditEvent.Outcome.SUCCESS, staff.userId(), "order", orderId.toString())
            .withDetail(detail));
  }
}
