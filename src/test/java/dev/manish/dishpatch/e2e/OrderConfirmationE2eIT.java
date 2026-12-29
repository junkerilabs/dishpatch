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
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.pricing.OrderChannel;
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
 * A placed order's confirmation over a real SMTP server (KAN-105): one email however often the
 * events are seen, the order as it was written, amounts in dollars and the time it was placed in
 * the location's zone, and for a guest a link that opens the order (KAN-208). A card order is
 * confirmed only once its payment arrives; a cash order as soon as it is placed.
 */
class OrderConfirmationE2eIT extends ApiE2eTest {

  private static final Pattern TOKEN = Pattern.compile("token=([A-Za-z0-9_-]{43})");

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private OrderRepository orders;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private ApplicationEventPublisher events;
  @Autowired private OrderStatuses statuses;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @Test
  void guestsCardOrder_isConfirmedOnceAfterPayment_andTheLinkInTheEmailOpensTheOrder() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveLocation(tenant);
    final UUID coupon = OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId());
    String number = orderNumber("GC");

    UUID order =
        place(
            tenant,
            menu ->
                OrderFixtures.guestPickup(
                    location, menu.burgerId(), menu.colaId(), menu.cheeseId(), number, coupon));
    assertNotConfirmed(order, number);
    pay(tenant, order);

    String email = text(mailbox().await(subject(number), OrderFixtures.GUEST_EMAIL));
    assertThat(email)
        .contains("Hi,")
        .doesNotContain("Ana")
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
        .get("/api/v1/orders/lookup/%s".formatted(Mailbox.find(TOKEN, email)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orderNumber")
        .isEqualTo(number);
    assertThat(received(number)).isEqualTo(1);
  }

  @Test
  void signedInCustomersCardOrder_isConfirmedAfterPaymentAtTheirAccountsAddress_withoutLink() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveLocation(tenant);
    String address = newEmail();
    final UUID customer = saveUser(tenant, address, Role.CUSTOMER).getId();
    String number = orderNumber("SC");

    UUID order =
        place(
            tenant,
            menu ->
                OrderFixtures.customerPickupPaidOnline(location, customer, menu.colaId(), number));
    assertNotConfirmed(order, number);
    pay(tenant, order);

    assertThat(text(mailbox().await(subject(number), address)))
        .containsPattern("Hi \\w")
        .contains("Cola")
        .doesNotContain("Check your order");
    assertThat(received(number)).isEqualTo(1);
  }

  @Test
  void cashOrder_isConfirmedOnceWhenPlaced_withoutAnyPayment() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveLocation(tenant);
    String address = newEmail();
    final UUID customer = saveUser(tenant, address, Role.CUSTOMER).getId();
    String number = orderNumber("CC");

    place(
        tenant, menu -> OrderFixtures.customerDelivery(location, customer, menu.colaId(), number));

    assertThat(text(mailbox().await(subject(number), address)))
        .contains("on its way")
        .contains("Cola")
        .contains("Saturday, December 19 at 12:00 PM EST");
    assertThat(received(number)).isEqualTo(1);
  }

  /** Writes the order and publishes its placement twice, as a repeated event would. */
  private UUID place(Tenant tenant, Function<OrderMenu, NewOrder> order) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              OrderMenu menu = OrderMenu.save(categories, items, groups);
              Order saved = orders.saveAndFlush(Order.place(order.apply(menu)));
              OrderPlaced placed =
                  new OrderPlaced(
                      saved.getId(),
                      saved.getLocationId(),
                      saved.getPlacedAt(),
                      OrderChannel.WEBSITE);
              events.publishEvent(placed);
              events.publishEvent(placed);
              return saved.getId();
            }));
  }

  /** Records the card payment twice, as payment providers may report it. */
  private void pay(Tenant tenant, UUID order) {
    for (int report = 0; report < 2; report++) {
      TwoTenants.as(
          tenant, () -> transactions.execute(status -> statuses.recordPaymentReceived(order)));
    }
  }

  /** No confirmation is waiting to go out for the order, and none has gone. */
  private void assertNotConfirmed(UUID order, String number) {
    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select count(*) from scheduled_tasks
                    where task_name = 'notification-order-confirmation' and task_instance = :id
                    """)
                .param("id", order.toString())
                .query(Long.class)
                .single())
        .isZero();
    assertThat(received(number)).isZero();
  }

  private long received(String number) {
    return Arrays.stream(smtp.getReceivedMessages())
        .filter(m -> subject(m).contains(number))
        .count();
  }

  private static String orderNumber(String prefix) {
    return "%s-%s".formatted(prefix, UUID.randomUUID().toString().substring(0, 8));
  }

  private static String subject(String number) {
    return "Your order %s is placed".formatted(number);
  }

  private static String subject(MimeMessage message) {
    try {
      return message.getSubject();
    } catch (MessagingException e) {
      throw new IllegalStateException(e);
    }
  }
}
