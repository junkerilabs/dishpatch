package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.notification.domain.TimeEmail;
import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OrderStatusMailerTest {

  private static final String REPLY_TO = TestData.email();

  private final OrderLookup orders = mock(OrderLookup.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final CustomerContacts customers = mock(CustomerContacts.class);
  private final GuestOrderLinks links = mock(GuestOrderLinks.class);
  private final OrderEmailSettings settings = mock(OrderEmailSettings.class);
  private static final Instant WANTED = Instant.parse("2027-03-19T22:00:00Z");

  private final Mailer mail = mock(Mailer.class);
  private final OrderStatusMailer mailer =
      new OrderStatusMailer(
          orders,
          locations,
          new OrderRecipients(
              customers,
              links,
              new OrderEmailProperties(URI.create("https://shop.test/o")),
              new StorefrontLinks(mock(StorefrontHosts.class))),
          settings,
          mail,
          new TransactionTemplate(mock(PlatformTransactionManager.class)));

  @Test
  void guest_hearsTheOrderIsReady_withTheirLinkAndTheLocationsReplyTo() {
    OrderView order = guestOrder();
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(settings.forLocation(order.locationId()))
        .thenReturn(new Choice(true, true, true, Optional.of(REPLY_TO)));
    when(links.issueLink(order.id())).thenReturn("tok");

    mailer.send(order.id(), OrderStatus.READY_FOR_PICKUP);

    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    assertThat(sent.getValue().subject()).isEqualTo("Your order MS-9 is ready to pick up");
    assertThat(sent.getValue().template()).isEqualTo("order-status");
    assertThat(sent.getValue().replyTo()).isEqualTo(REPLY_TO);
    assertThat(sent.getValue().variables())
        .containsEntry("update", "READY")
        .containsEntry("locationName", "")
        .containsEntry("placedAt", "Monday, March 15 at 12:00 PM UTC")
        .containsEntry("link", "https://shop.test/o?token=tok");
  }

  @Test
  void customerWhoTurnedUpdatesOff_hearsOnlyAboutCancellation() {
    UUID customer = UUID.randomUUID();
    OrderView order = customerOrder(customer);
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(settings.forLocation(order.locationId())).thenReturn(Choice.DEFAULT);
    when(settings.wantsOrderUpdates(customer)).thenReturn(false);
    when(customers.find(customer))
        .thenReturn(Optional.of(new CustomerContacts.Contact(TestData.email(), "Bo")));

    mailer.send(order.id(), OrderStatus.CONFIRMED);
    verify(mail, never()).send(any());

    mailer.send(order.id(), OrderStatus.CANCELLED);
    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    assertThat(sent.getValue().subject()).isEqualTo("Your order MS-9 is cancelled");
    assertThat(sent.getValue().replyTo()).isNull();
  }

  @Test
  void nothingIsSent_whenTheLocationOptsOutOrTheOrderOrCustomerIsGone() {
    UUID customer = UUID.randomUUID();
    OrderView order = customerOrder(customer);
    UUID missing = UUID.randomUUID();
    when(orders.find(missing)).thenReturn(Optional.empty());
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(settings.forLocation(order.locationId()))
        .thenReturn(new Choice(false, true, true, Optional.empty()));
    when(customers.find(customer)).thenReturn(Optional.empty());

    mailer.send(missing, OrderStatus.CONFIRMED);
    mailer.send(order.id(), OrderStatus.CONFIRMED);
    mailer.send(order.id(), OrderStatus.PREPARING);
    mailer.send(order.id(), OrderStatus.OUT_FOR_DELIVERY);

    verify(mail, never()).send(any());
  }

  @Test
  void updateThatWaitedUntilTheOrderWasCancelled_isDropped() {
    OrderView cancelled = withStatus(guestOrder(), OrderStatus.CANCELLED);
    when(orders.find(cancelled.id())).thenReturn(Optional.of(cancelled));
    when(settings.forLocation(cancelled.locationId())).thenReturn(Choice.DEFAULT);
    when(links.issueLink(cancelled.id())).thenReturn("tok");

    mailer.send(cancelled.id(), OrderStatus.OUT_FOR_DELIVERY);
    verify(mail, never()).send(any());
    verify(links, never()).issueLink(any());

    mailer.send(cancelled.id(), OrderStatus.CANCELLED);
    verify(mail).send(any());
  }

  @Test
  void locationThatSendsNoOrderEmails_stillEmailsCancellations() {
    OrderView order = guestOrder();
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(settings.forLocation(order.locationId())).thenReturn(Choice.DEFAULT);
    when(locations.find(order.locationId()))
        .thenReturn(
            Optional.of(
                OrderConfirmationMailerTest.withoutOrderEmails(
                    OrderConfirmationMailerTest.location(order.locationId()))));
    when(links.issueLink(order.id())).thenReturn("tok");

    mailer.send(order.id(), OrderStatus.READY_FOR_PICKUP);
    verify(mail, never()).send(any());

    mailer.send(order.id(), OrderStatus.CANCELLED);
    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    assertThat(sent.getValue().subject()).isEqualTo("Your order MS-9 is cancelled");
  }

  private static OrderView withStatus(OrderView order, OrderStatus status) {
    return new OrderView(
        order.id(),
        order.locationId(),
        order.orderNumber(),
        status,
        order.placedAt(),
        order.requestedTime(),
        Optional.empty(),
        false,
        order.customerId(),
        order.guest(),
        order.deliveryAddress(),
        order.lines(),
        order.totals(),
        order.payment(),
        order.specialInstructions(),
        OrderSource.WEBSITE,
        Fulfillment.PICKUP,
        Optional.empty(),
        Optional.empty());
  }

  private static OrderView guestOrder() {
    return order(Optional.empty(), Optional.of(new OrderView.Guest("Ana", TestData.email(), "+1")));
  }

  private static OrderView customerOrder(UUID customer) {
    return order(Optional.of(customer), Optional.empty());
  }

  private static OrderView order(Optional<UUID> customer, Optional<OrderView.Guest> guest) {
    Money zero = Money.of("0.00", "USD");
    return new OrderView(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "MS-9",
        OrderStatus.CONFIRMED,
        Instant.parse("2027-03-15T12:00:00Z"),
        Optional.empty(),
        Optional.empty(),
        false,
        customer,
        guest,
        Optional.empty(),
        List.of(),
        new OrderView.Totals(zero, zero, zero, zero, zero, zero, zero, zero, zero, zero),
        OrderView.Payment.CASH_DUE,
        "",
        OrderSource.WEBSITE,
        Fulfillment.PICKUP,
        Optional.empty(),
        Optional.empty());
  }

  @Test
  void movedOrder_isAlwaysEmailed_withItsNewTime_andTheReminderIsOptional() {
    UUID customer = UUID.randomUUID();
    OrderView order = scheduled(customerOrder(customer), OrderStatus.CONFIRMED);
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(settings.forLocation(order.locationId())).thenReturn(Choice.DEFAULT);
    when(settings.wantsOrderUpdates(customer)).thenReturn(false);
    when(customers.find(customer))
        .thenReturn(Optional.of(new CustomerContacts.Contact(TestData.email(), "Bo")));

    mailer.sendTime(about(order, TimeEmail.REMINDER, WANTED));
    verify(mail, never()).send(any());

    mailer.sendTime(about(order, TimeEmail.MOVED, WANTED));
    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    assertThat(sent.getValue().subject()).isEqualTo("Your order MS-9 has a new time");
    assertThat(sent.getValue().template()).isEqualTo("order-status");
    assertThat(sent.getValue().variables())
        .containsEntry("update", "MOVED")
        .containsEntry("requestedTime", "Friday, March 19 at 10:00 PM UTC");

    when(settings.wantsOrderUpdates(customer)).thenReturn(true);
    mailer.sendTime(about(order, TimeEmail.REMINDER, WANTED));
    verify(mail, times(2)).send(sent.capture());
    assertThat(sent.getValue().subject()).isEqualTo("Your order MS-9 is coming up");
  }

  @Test
  void timeEmail_isDropped_onceTheOrderHasAnotherTimeOrIsOverOrUnpaid() {
    OrderView moved = scheduled(guestOrder(), OrderStatus.CONFIRMED);
    OrderView cancelled = scheduled(guestOrder(), OrderStatus.CANCELLED);
    OrderView pickedUp = scheduled(guestOrder(), OrderStatus.PICKED_UP);
    OrderView unpaid =
        OrderConfirmationMailerTest.withPayment(
            scheduled(guestOrder(), OrderStatus.PENDING), OrderView.Payment.AWAITING_CARD_PAYMENT);
    for (OrderView order : List.of(moved, cancelled, pickedUp, unpaid)) {
      when(orders.find(order.id())).thenReturn(Optional.of(order));
      when(settings.forLocation(order.locationId())).thenReturn(Choice.DEFAULT);
    }

    mailer.sendTime(about(moved, TimeEmail.REMINDER, WANTED.minusSeconds(900)));
    mailer.sendTime(about(cancelled, TimeEmail.REMINDER, WANTED));
    mailer.sendTime(about(pickedUp, TimeEmail.MOVED, WANTED));
    mailer.sendTime(about(unpaid, TimeEmail.REMINDER, WANTED));

    verify(mail, never()).send(any());
    verify(links, never()).issueLink(any());
  }

  private static OrderTimeEmailTask about(OrderView order, TimeEmail email, Instant time) {
    return new OrderTimeEmailTask(order.id(), email, time, UUID.randomUUID(), "request");
  }

  private static OrderView scheduled(OrderView order, OrderStatus status) {
    return new OrderView(
        order.id(),
        order.locationId(),
        order.orderNumber(),
        status,
        order.placedAt(),
        Optional.of(WANTED),
        Optional.of(WANTED.minusSeconds(1800)),
        false,
        order.customerId(),
        order.guest(),
        order.deliveryAddress(),
        order.lines(),
        order.totals(),
        order.payment(),
        order.specialInstructions(),
        OrderSource.WEBSITE,
        Fulfillment.PICKUP,
        Optional.empty(),
        Optional.empty());
  }
}
