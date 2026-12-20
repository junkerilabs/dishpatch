package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TwoTenants;
import jakarta.mail.internet.MimeMessage;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Order status emails over real HTTP and SMTP (KAN-106): the location chooses which updates go out
 * and where replies go, owners and their managers change that, and a customer who turned updates
 * off still hears about a cancellation.
 */
class OrderStatusEmailE2eIT extends ApiE2eTest {

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private OrderStatuses statuses;
  @Autowired private DataSource dataSource;

  @Test
  void locationChoosesTheUpdates_andCustomersCanTurnTheOptionalOnesOff() throws Exception {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String ownerEmail = newEmail();
    final StaffMember owner = StaffMember.owner(saveUser(tenant, ownerEmail, Role.OWNER).getId());
    ApiSession ownerSession = browser(tenant);
    ownerSession.signIn(ownerEmail, PASSWORD);
    String settingsPath = "/api/v1/locations/" + location + "/email-settings";

    ownerSession
        .get(settingsPath)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"0\"")
        .expectBody()
        .jsonPath("$.orderConfirmed")
        .isEqualTo(true);
    ownerSession
        .send(
            HttpMethod.PUT,
            settingsPath,
            Map.of(
                "orderConfirmed", false,
                "orderReady", true,
                "orderOutForDelivery", true,
                "orderCancelled", true,
                "replyTo", "hello@mainstreet.test"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"");
    ownerSession
        .get("/api/v1/locations/" + UUID.randomUUID() + "/email-settings")
        .expectStatus()
        .isNotFound();

    String customerEmail = newEmail();
    UUID customer = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    UUID first = order(tenant, location, customer);

    move(tenant, owner, first, OrderStatus.CONFIRMED, 0);
    move(tenant, owner, first, OrderStatus.OUT_FOR_DELIVERY, 1);
    MimeMessage onItsWay =
        mailbox().await("Your order " + number(first) + " is on its way", customerEmail);
    assertThat(text(onItsWay)).contains("is on its way");
    assertThat(onItsWay.getReplyTo()[0].toString()).isEqualTo("hello@mainstreet.test");
    assertThat(subjects())
        .noneMatch(subject -> subject.equals("Your order " + number(first) + " is accepted"));

    ApiSession customerSession = browser(tenant);
    customerSession.signIn(customerEmail, PASSWORD);
    customerSession
        .send(
            HttpMethod.PUT,
            "/api/v1/me/email-preferences",
            Map.of("orderUpdates", false),
            headers -> {})
        .expectStatus()
        .isOk();
    customerSession
        .get("/api/v1/me/email-preferences")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orderUpdates")
        .isEqualTo(false);

    UUID second = order(tenant, location, customer);
    move(tenant, owner, second, OrderStatus.OUT_FOR_DELIVERY, 0);
    move(tenant, owner, second, OrderStatus.CANCELLED, 1);
    mailbox().await("Your order " + number(second) + " is cancelled", customerEmail);
    await().atMost(Duration.ofSeconds(30)).until(() -> pendingEmailTasks(second) == 0);
    assertThat(subjects())
        .noneMatch(subject -> subject.equals("Your order " + number(second) + " is on its way"));

    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    manager
        .get(settingsPath)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
  }

  private UUID order(Tenant tenant, UUID location, UUID customer) {
    String number = "SE-" + UUID.randomUUID().toString().substring(0, 8);
    return stripeOrders.save(
        tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, number));
  }

  private void move(Tenant tenant, StaffMember staff, UUID order, OrderStatus to, long version) {
    TwoTenants.as(
        tenant,
        () ->
            statuses.changeByStaff(
                order, to, IfMatch.require(IfMatch.etag(version).formattedTag()), "", staff));
  }

  private String number(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select order_number from orders where id = :id")
        .param("id", order)
        .query(String.class)
        .single();
  }

  private long pendingEmailTasks(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from scheduled_tasks where task_instance like :order")
        .param("order", order + "-%")
        .query(Long.class)
        .single();
  }

  private java.util.List<String> subjects() {
    return java.util.Arrays.stream(smtp.getReceivedMessages())
        .map(message -> {
          try {
            return message.getSubject();
          } catch (jakarta.mail.MessagingException e) {
            throw new IllegalStateException(e);
          }
        })
        .toList();
  }
}
