package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.RefundNotices;
import dev.manish.dishpatch.payment.RefundNotices.RefundNotice;
import dev.manish.dishpatch.payment.RefundNotices.Way;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OrderRefundMailerTest {

  private static final UUID REFUND = UUID.randomUUID();
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final String ADDRESS = TestData.email();

  private final RefundNotices refunds = mock(RefundNotices.class);
  private final OrderLookup orders = mock(OrderLookup.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final CustomerContacts customers = mock(CustomerContacts.class);
  private final OrderEmailSettings settings = mock(OrderEmailSettings.class);
  private final OrderStatusMailer updates = mock(OrderStatusMailer.class);
  private final Mailer mail = mock(Mailer.class);
  private final OrderRefundMailer mailer =
      new OrderRefundMailer(
          refunds,
          orders,
          locations,
          new OrderRecipients(
              customers,
              mock(GuestOrderLinks.class),
              new OrderEmailProperties(URI.create("https://shop.test/o")),
              new StorefrontLinks(mock(StorefrontHosts.class))),
          settings,
          updates,
          mail,
          new TransactionTemplate(mock(PlatformTransactionManager.class)));
  private final OrderView order =
      OrderConfirmationMailerTest.order(Optional.of(CUSTOMER), Optional.empty(), "0.00");

  @BeforeEach
  void customersOrder_withUpdatesTurnedOff() {
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(locations.find(order.locationId()))
        .thenReturn(Optional.of(OrderConfirmationMailerTest.location(order.locationId())));
    when(settings.forLocation(order.locationId())).thenReturn(Choice.DEFAULT);
    when(settings.wantsOrderUpdates(CUSTOMER)).thenReturn(false);
    when(customers.find(CUSTOMER))
        .thenReturn(Optional.of(new CustomerContacts.Contact(ADDRESS, "Bo")));
  }

  @Test
  void partRefund_saysTheDishesTheAmountAndTheCard() {
    OrderView.Line burger = order.lines().getFirst();
    refunded("10.50", false, Map.of(burger.id(), 1), Way.CARD, "Visa ending in 4242");

    mailer.send(order.id(), REFUND, false);

    MailMessage sent = sent();
    assertThat(sent.to()).isEqualTo(ADDRESS);
    assertThat(sent.guest()).isTrue();
    assertThat(sent.subject()).isEqualTo("Refund for order MS-7");
    assertThat(sent.template()).isEqualTo("order-refund");
    assertThat(sent.variables())
        .containsEntry("amount", "$10.50")
        .containsEntry("inFull", false)
        .containsEntry("cancelled", false)
        .containsEntry("items", List.of("1 × Burger"))
        .containsEntry("way", "Visa ending in 4242")
        .containsEntry("byCard", true);
  }

  @Test
  void cancelledOrdersRefund_saysBoth() {
    refunded("22.52", true, Map.of(), Way.CARD, "Visa ending in 4242");

    mailer.send(order.id(), REFUND, true);

    assertThat(sent().subject()).isEqualTo("Your order MS-7 is cancelled and refunded");
    assertThat(sent().variables()).containsEntry("cancelled", true).containsEntry("inFull", true);
    verify(updates, never()).send(any(), any());
  }

  @ParameterizedTest
  @CsvSource({
    "CARD, The way you paid, true",
    "CARD_MACHINE, Your card, false",
    "CASH, Cash at the counter, false",
    "GIFT_CARD, Your gift card, false",
    "OTHER, The way you paid, false"
  })
  void everyWay_isNamed_andOnlyStripesCardsTakeDays(Way way, String words, boolean byCard) {
    refunded("5.00", false, Map.of(), way, null);

    mailer.send(order.id(), REFUND, false);

    assertThat(sent().variables()).containsEntry("way", words).containsEntry("byCard", byCard);
  }

  @Test
  void refundThatFailedMeanwhile_isNotTold_butTheCancellationStillIs() {
    when(refunds.find(REFUND)).thenReturn(Optional.empty());

    mailer.send(order.id(), REFUND, false);
    verify(updates, never()).send(any(), any());

    mailer.send(order.id(), REFUND, true);
    verify(updates).send(order.id(), OrderStatus.CANCELLED);
    verify(mail, never()).send(any());
  }

  @Test
  void nothingIsSent_whenOrderEmailsAreOff_orNobodyLeftAnAddress() {
    refunded("5.00", false, Map.of(), Way.CASH, null);
    when(customers.find(CUSTOMER)).thenReturn(Optional.empty());
    mailer.send(order.id(), REFUND, false);

    when(customers.find(CUSTOMER))
        .thenReturn(Optional.of(new CustomerContacts.Contact(ADDRESS, "Bo")));
    when(locations.find(order.locationId()))
        .thenReturn(
            Optional.of(
                OrderConfirmationMailerTest.withoutOrderEmails(
                    OrderConfirmationMailerTest.location(order.locationId()))));
    mailer.send(order.id(), REFUND, false);

    verify(mail, never()).send(any());
  }

  private void refunded(
      String amount, boolean inFull, Map<UUID, Integer> units, Way way, String card) {
    when(refunds.find(REFUND))
        .thenReturn(
            Optional.of(
                new RefundNotice(
                    order.id(),
                    Money.of(amount, "USD"),
                    inFull,
                    units,
                    way,
                    Optional.ofNullable(card))));
  }

  private MailMessage sent() {
    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    return sent.getValue();
  }
}
