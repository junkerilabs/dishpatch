package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TwoTenants;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A placed order's confirmation over a real SMTP server (KAN-105): one email, sent once the card
 * payment arrives, however often the events are seen, the order as it was written, amounts in
 * dollars and the time in the location's zone, and for a guest a link that opens the order
 * (KAN-208).
 */
class OrderConfirmationE2eIT extends ApiE2eTest {

  private static final Pattern TOKEN = Pattern.compile("token=([A-Za-z0-9_-]{43})");

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private OrderRepository orders;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private ApplicationEventPublisher events;
  @Autowired private PayableOrders payableOrders;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @Test
  void guest_isConfirmedOnce_andTheLinkInTheEmailOpensTheOrder() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveLocation(tenant);
    final UUID coupon = OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId());
    String number = "GC-" + UUID.randomUUID().toString().substring(0, 8);

    UUID order =
        place(
            tenant,
            menu ->
                OrderFixtures.guestPickup(
                    location, menu.burgerId(), menu.colaId(), menu.cheeseId(), number, coupon));

    String email = text(mailbox().await("Your order " + number + " is placed", "ana@example.com"));
    assertThat(email)
        .contains("Hi Ana,")
        .contains("ready to pick up")
        .contains("Burger")
        .contains("Extras: Cheese")
        .contains("Cola")
        .contains("Saturday, December 19 at 12:00 PM EST")
        .containsPattern("Total: \\$\\d+\\.\\d{2}");
    // The link works for 30 days after the order, so the order is moved to today first.
    JdbcClient.create(dataSource)
        .sql("update orders set placed_at = now() where id = :id")
        .param("id", order)
        .update();
    browser(tenant)
        .get("/api/v1/orders/lookup/" + Mailbox.find(TOKEN, email))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orderNumber")
        .isEqualTo(number);
    assertThat(Arrays.stream(smtp.getReceivedMessages()).filter(m -> subject(m).contains(number)))
        .hasSize(1);
  }

  @Test
  void signedInCustomer_isConfirmedAtTheirAccountsAddress_withoutLink() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveLocation(tenant);
    String address = newEmail();
    final UUID customer = saveUser(tenant, address, Role.CUSTOMER).getId();
    String number = "SC-" + UUID.randomUUID().toString().substring(0, 8);

    place(
        tenant,
        menu -> OrderFixtures.customerPickupPaidOnline(location, customer, menu.colaId(), number));

    assertThat(text(mailbox().await("Your order " + number + " is placed", address)))
        .contains("Cola")
        .doesNotContain("Check your order");
  }

  private UUID place(Tenant tenant, Function<OrderMenu, NewOrder> order) {
    UUID id =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(status -> {
                  OrderMenu menu = OrderMenu.save(categories, items, groups);
                  Order saved = orders.saveAndFlush(Order.place(order.apply(menu)));
                  OrderPlaced placed =
                      new OrderPlaced(saved.getId(), saved.getLocationId(), saved.getPlacedAt());
                  events.publishEvent(placed);
                  events.publishEvent(placed);
                  return saved.getId();
                }));
    // Paid by card: the confirmation waits for the payment, reported twice as providers may.
    for (int report = 0; report < 2; report++) {
      TwoTenants.as(
          tenant,
          () ->
              transactions.execute(status -> {
                payableOrders.markPaid(id);
                return null;
              }));
    }
    return id;
  }

  private static String subject(MimeMessage message) {
    try {
      return message.getSubject();
    } catch (MessagingException e) {
      throw new IllegalStateException(e);
    }
  }
}
