package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OrderConfirmationMailerTest {

  private static final String GUEST_EMAIL = TestData.email();
  private static final String CUSTOMER_EMAIL = TestData.email();
  private static final String REPLY_TO = TestData.email();
  private static final Instant PLACED_AT = Instant.parse("2027-03-15T23:30:00Z");

  private final OrderLookup orders = mock(OrderLookup.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final CustomerContacts customers = mock(CustomerContacts.class);
  private final GuestOrderLinks links = mock(GuestOrderLinks.class);
  private final Mailer mail = mock(Mailer.class);
  private final OrderEmailSettings settings = mock(OrderEmailSettings.class);
  private final StorefrontHosts storefronts = mock(StorefrontHosts.class);
  private final OrderConfirmationMailer mailer =
      new OrderConfirmationMailer(
          orders,
          locations,
          new OrderRecipients(
              customers,
              links,
              new OrderEmailProperties(URI.create("https://shop.test/orders/lookup")),
              new StorefrontLinks(storefronts)),
          settings,
          mail,
          new TransactionTemplate(mock(PlatformTransactionManager.class)));

  @Test
  void guestOrder_isConfirmedWithItsLink_amountsAndTheLocationsTime() {
    OrderView order =
        order(Optional.empty(), Optional.of(new OrderView.Guest("Ana", GUEST_EMAIL, "+1")), "2.00");
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(locations.find(order.locationId())).thenReturn(Optional.of(location(order.locationId())));
    when(links.issueLink(order.id())).thenReturn("tok-en");
    when(settings.forLocation(order.locationId()))
        .thenReturn(new Choice(true, true, true, Optional.of(REPLY_TO)));

    mailer.send(order.id());

    MailMessage sent = sent();
    assertThat(sent.to()).isEqualTo(GUEST_EMAIL);
    assertThat(sent.replyTo()).isEqualTo(REPLY_TO);
    assertThat(sent.subject()).isEqualTo("Your order MS-7 is placed");
    assertThat(sent.template()).isEqualTo("order-confirmation");
    Map<String, Object> variables = sent.variables();
    assertThat(variables)
        .containsEntry("name", "")
        .containsEntry("locationName", "Main Street")
        .containsEntry("delivery", false)
        .containsEntry("placedAt", "Monday, March 15 at 7:30 PM EDT")
        .containsEntry("requestedTime", "")
        .containsEntry("link", "https://shop.test/orders/lookup?token=tok-en");
    assertThat(variables.get("lines"))
        .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
        .singleElement()
        .isEqualTo(
            Map.of(
                "quantity", 2,
                "name", "Burger",
                "choices", List.of("Extras: Cheese"),
                "note", "",
                "total", "$21.00",
                "off", ""));
    assertThat(variables.get("totals"))
        .isEqualTo(
            List.of(
                Map.of("label", "Subtotal", "amount", "$21.00"),
                Map.of("label", "Discount", "amount", "-$2.00"),
                Map.of("label", "Tax", "amount", "$1.52"),
                Map.of("label", "Tip", "amount", "$3.00"),
                Map.of("label", "Total", "amount", "$23.52")));
  }

  @Test
  @SuppressWarnings("try")
  void guestOrder_restaurantWithVerifiedDomain_linksToItsStorefront() {
    OrderView order =
        order(Optional.empty(), Optional.of(new OrderView.Guest("Ana", GUEST_EMAIL, "+1")), "2.00");
    UUID tenantId = UUID.randomUUID();
    String domain = TestData.domain();
    when(storefronts.primaryHost(tenantId)).thenReturn(Optional.of(domain));
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(locations.find(order.locationId())).thenReturn(Optional.of(location(order.locationId())));
    when(links.issueLink(order.id())).thenReturn("tok-en");
    when(settings.forLocation(order.locationId()))
        .thenReturn(new Choice(true, true, true, Optional.of(REPLY_TO)));

    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      mailer.send(order.id());
    }

    assertThat(sent().variables())
        .containsEntry("link", "https://%s/orders/lookup?token=tok-en".formatted(domain));
  }

  @Test
  void eachFee_isItsOwnLine_andOnlyWhenTheOrderHasIt() {
    OrderView placed =
        order(Optional.empty(), Optional.of(new OrderView.Guest("Ana", GUEST_EMAIL, "+1")), "0");
    OrderView order =
        new OrderView(
            placed.id(),
            placed.locationId(),
            placed.orderNumber(),
            placed.status(),
            placed.placedAt(),
            placed.requestedTime(),
            Optional.empty(),
            false,
            placed.customerId(),
            placed.guest(),
            placed.deliveryAddress(),
            placed.lines(),
            new OrderView.Totals(
                usd("21.00"),
                usd("0.00"),
                usd("1.68"),
                usd("1.50"),
                usd("1.00"),
                usd("0.35"),
                usd("0.00"),
                usd("0.00"),
                usd("25.53"),
                usd("0.00")),
            placed.payment(),
            placed.specialInstructions(),
            OrderSource.WEBSITE,
            placed.fulfillment(),
            placed.label(),
            Optional.empty());
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(locations.find(order.locationId())).thenReturn(Optional.of(location(order.locationId())));
    when(links.issueLink(order.id())).thenReturn("tok-en");
    when(settings.forLocation(order.locationId()))
        .thenReturn(new Choice(true, true, true, Optional.of(REPLY_TO)));

    mailer.send(order.id());

    assertThat(sent().variables().get("totals"))
        .isEqualTo(
            List.of(
                Map.of("label", "Subtotal", "amount", "$21.00"),
                Map.of("label", "Tax", "amount", "$1.68"),
                Map.of("label", "Restaurant fee", "amount", "$1.50"),
                Map.of("label", "Service fee", "amount", "$1.00"),
                Map.of("label", "Credit card surcharge", "amount", "$0.35"),
                Map.of("label", "Total", "amount", "$25.53")));
  }

  @Test
  void signedInCustomer_isWrittenToAtTheirAccountsAddress_withoutLink() {
    UUID customer = UUID.randomUUID();
    OrderView order = order(Optional.of(customer), Optional.empty(), "0.00");
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(locations.find(order.locationId())).thenReturn(Optional.empty());
    when(customers.find(customer))
        .thenReturn(Optional.of(new CustomerContacts.Contact(CUSTOMER_EMAIL, "Bo")));
    when(settings.forLocation(order.locationId())).thenReturn(Choice.DEFAULT);

    mailer.send(order.id());

    MailMessage sent = sent();
    assertThat(sent.to()).isEqualTo(CUSTOMER_EMAIL);
    assertThat(sent.replyTo()).isNull();
    assertThat(sent.variables())
        .containsEntry("link", "")
        .containsEntry("locationName", "")
        .containsEntry("placedAt", "Monday, March 15 at 11:30 PM UTC");
    assertThat(sent.variables().get("totals").toString()).doesNotContain("Discount");
    verify(links, never()).issueLink(any());
  }

  @Test
  void nothingIsSent_forMissingOrdersOrUnreachableCustomers() {
    UUID missing = UUID.randomUUID();
    UUID customer = UUID.randomUUID();
    OrderView order = order(Optional.of(customer), Optional.empty(), "0.00");
    when(orders.find(missing)).thenReturn(Optional.empty());
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(customers.find(customer)).thenReturn(Optional.empty());

    mailer.send(missing);
    mailer.send(order.id());

    verify(mail, never()).send(any());
  }

  @Test
  void locationThatSendsNoOrderEmails_confirmsNothing_andIssuesNoLink() {
    OrderView order =
        order(Optional.empty(), Optional.of(new OrderView.Guest("Ana", GUEST_EMAIL, "+1")), "0.00");
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    when(locations.find(order.locationId()))
        .thenReturn(Optional.of(withoutOrderEmails(location(order.locationId()))));

    mailer.send(order.id());

    verify(mail, never()).send(any());
    verify(links, never()).issueLink(any());

    // A receipt that staff send goes out all the same.
    when(links.issueLink(order.id())).thenReturn("tok-en");
    when(settings.forLocation(order.locationId())).thenReturn(Choice.DEFAULT);
    mailer.sendReceipt(order.id());
    assertThat(sent().subject()).isEqualTo("Your order MS-7 is placed");
  }

  /** Someone at the counter need not leave an address (KAN-367). */
  @Test
  void walkInWithoutEmail_isSentNothing_andGetsNoLink() {
    OrderView order =
        order(
            Optional.empty(),
            Optional.of(
                new OrderView.Guest(Optional.of("Dana"), Optional.empty(), Optional.empty())),
            "0.00");
    when(orders.find(order.id())).thenReturn(Optional.of(order));

    mailer.send(order.id());

    verify(mail, never()).send(any());
    verify(links, never()).issueLink(any());
  }

  @Test
  void cardOrder_isNotConfirmedUntilItsPaymentArrives() {
    OrderView paid =
        order(Optional.empty(), Optional.of(new OrderView.Guest("Ana", GUEST_EMAIL, "+1")), "0.00");
    OrderView unpaid = withPayment(paid, OrderView.Payment.AWAITING_CARD_PAYMENT);
    when(orders.find(paid.id())).thenReturn(Optional.of(unpaid));

    mailer.send(paid.id());

    verify(mail, never()).send(any());
    verify(links, never()).issueLink(any());
  }

  private MailMessage sent() {
    ArgumentCaptor<MailMessage> message = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(message.capture());
    return message.getValue();
  }

  /**
   * The same order with another payment state.
   *
   * @param order the order
   * @param payment its payment state
   * @return the copy
   */
  static OrderView withPayment(OrderView order, OrderView.Payment payment) {
    return new OrderView(
        order.id(),
        order.locationId(),
        order.orderNumber(),
        order.status(),
        order.placedAt(),
        order.requestedTime(),
        Optional.empty(),
        false,
        order.customerId(),
        order.guest(),
        order.deliveryAddress(),
        order.lines(),
        order.totals(),
        payment,
        order.specialInstructions(),
        OrderSource.WEBSITE,
        Fulfillment.PICKUP,
        Optional.empty(),
        Optional.empty());
  }

  /**
   * A paid order of two burgers.
   *
   * @param customer the signed-in customer, if any
   * @param guest the guest, if any
   * @param discount the discount amount
   * @return the order
   */
  static OrderView order(
      Optional<UUID> customer, Optional<OrderView.Guest> guest, String discount) {
    return new OrderView(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "MS-7",
        OrderStatus.PENDING,
        PLACED_AT,
        Optional.empty(),
        Optional.empty(),
        false,
        customer,
        guest,
        Optional.empty(),
        List.of(
            new OrderView.Line(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Burger",
                2,
                0,
                new BigDecimal("10.50"),
                new BigDecimal("21.00"),
                List.of(
                    new OrderView.Modifier(UUID.randomUUID(), "Extras", "Cheese", BigDecimal.ONE)),
                "No onions")),
        new OrderView.Totals(
            usd("21.00"),
            usd(discount),
            usd("1.52"),
            usd("0.00"),
            usd("0.00"),
            usd("0.00"),
            usd("0.00"),
            usd("3.00"),
            usd("23.52"),
            usd("0.00")),
        OrderView.Payment.PAID,
        "",
        OrderSource.WEBSITE,
        Fulfillment.PICKUP,
        Optional.empty(),
        Optional.empty());
  }

  static LocationProfile withoutOrderEmails(LocationProfile location) {
    return new LocationProfile(
        location.id(),
        location.name(),
        location.address(),
        location.phone(),
        location.timeZone(),
        location.currency(),
        false);
  }

  static LocationProfile location(UUID id) {
    return new LocationProfile(
        id,
        "Main Street",
        new LocationProfiles.Address("1 Main St", "", "New York", "NY", "10001", "US"),
        "+12125550123",
        ZoneId.of("America/New_York"),
        Currency.getInstance("USD"),
        true);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
