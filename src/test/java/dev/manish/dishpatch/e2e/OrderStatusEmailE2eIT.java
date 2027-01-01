package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.order.application.OrderStatuses.Why;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import jakarta.mail.internet.MimeMessage;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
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
 * off still hears about a cancellation. A location can also turn every order email off.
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
    String settingsPath = settingsPath(location);
    String replyTo = TestData.email();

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
                "replyTo", replyTo),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"");
    ownerSession.get(settingsPath(UUID.randomUUID())).expectStatus().isNotFound();

    String customerEmail = newEmail();
    UUID customer = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    UUID first = order(tenant, location, customer);

    move(tenant, owner, first, OrderStatus.CONFIRMED, 0);
    move(tenant, owner, first, OrderStatus.OUT_FOR_DELIVERY, 1);
    MimeMessage onItsWay =
        mailbox().await("Your order %s is on its way".formatted(number(first)), customerEmail);
    assertThat(text(onItsWay))
        .contains("is on its way")
        .contains("Placed Saturday, December 19 at 12:00 PM EST");
    assertThat(onItsWay.getReplyTo()[0].toString()).isEqualTo(replyTo);
    assertThat(subjects())
        .noneMatch(subject -> subject.equals("Your order %s is accepted".formatted(number(first))));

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
    // A cancellation is sent even though the customer turned order updates off.
    mailbox().await("Your order %s is cancelled".formatted(number(second)), customerEmail);
    await().atMost(Duration.ofSeconds(30)).until(() -> pendingEmailTasks(second) == 0);
    assertThat(subjects())
        .noneMatch(
            subject -> subject.equals("Your order %s is on its way".formatted(number(second))));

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

  @Test
  void stepTakenBackAndMadeAgain_isEmailedOnce() throws Exception {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String ownerEmail = newEmail();
    StaffMember owner = StaffMember.owner(saveUser(tenant, ownerEmail, Role.OWNER).getId());
    String customerEmail = newEmail();
    UUID order = order(tenant, location, saveUser(tenant, customerEmail, Role.CUSTOMER).getId());
    move(tenant, owner, order, OrderStatus.CONFIRMED, 0);
    move(tenant, owner, order, OrderStatus.OUT_FOR_DELIVERY, 1);
    String subject = "Your order %s is on its way".formatted(number(order));
    mailbox().await(subject, customerEmail);
    await().atMost(Duration.ofSeconds(30)).until(() -> pendingEmailTasks(order) == 0);

    ApiSession ownerSession = browser(tenant);
    ownerSession.signIn(ownerEmail, PASSWORD);
    ownerSession
        .send(
            HttpMethod.POST,
            "/api/v1/orders/%s/status/undo".formatted(order),
            null,
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
    move(tenant, owner, order, OrderStatus.OUT_FOR_DELIVERY, 3);
    move(tenant, owner, order, OrderStatus.CANCELLED, 4);

    // Its own email comes after whatever the second step would have sent.
    mailbox().await("Your order %s is cancelled".formatted(number(order)), customerEmail);
    await().atMost(Duration.ofSeconds(30)).until(() -> pendingEmailTasks(order) == 0);
    assertThat(mailbox().count(subject, customerEmail)).isEqualTo(1);
  }

  /** The owner's switch stops every order email; what it held back is not sent later. */
  @Test
  void locationWithOrderEmailsOff_sendsNone_exceptReceiptsThatStaffSend() throws Exception {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String ownerEmail = newEmail();
    StaffMember owner = StaffMember.owner(saveUser(tenant, ownerEmail, Role.OWNER).getId());
    String customerEmail = newEmail();
    UUID customer = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    ApiSession ownerSession = browser(tenant);
    ownerSession.signIn(ownerEmail, PASSWORD);

    sendOrderEmails(location, false);
    UUID quiet = order(tenant, location, customer);
    move(tenant, owner, quiet, OrderStatus.CONFIRMED, 0);
    move(tenant, owner, quiet, OrderStatus.CANCELLED, 1);
    await().atMost(Duration.ofSeconds(30)).until(() -> pendingEmailTasks(quiet) == 0);
    UUID asked = order(tenant, location, customer);
    ownerSession
        .post("/api/v1/orders/%s/receipt-emails".formatted(asked), Map.of())
        .expectStatus()
        .isAccepted();
    mailbox().await("Your order %s is placed".formatted(number(asked)), customerEmail);

    sendOrderEmails(location, true);
    UUID heard = order(tenant, location, customer);
    move(tenant, owner, heard, OrderStatus.CANCELLED, 0);
    mailbox().await("Your order %s is cancelled".formatted(number(heard)), customerEmail);
    assertThat(subjects()).noneMatch(subject -> subject.contains(number(quiet)));
  }

  private void sendOrderEmails(UUID location, boolean on) {
    JdbcClient.create(dataSource)
        .sql(
            """
            update locations
            set settings = jsonb_set(settings, '{sendOrderEmails}', to_jsonb(:on))
            where id = :id
            """)
        .param("on", on)
        .param("id", location)
        .update();
  }

  private static String settingsPath(UUID location) {
    return "/api/v1/locations/%s/email-settings".formatted(location);
  }

  private UUID order(Tenant tenant, UUID location, UUID customer) {
    String number = "SE-%s".formatted(UUID.randomUUID().toString().substring(0, 8));
    return stripeOrders.save(
        tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, number));
  }

  private void move(Tenant tenant, StaffMember staff, UUID order, OrderStatus to, long version) {
    TwoTenants.as(
        tenant,
        () ->
            statuses.changeByStaff(
                order,
                to,
                IfMatch.require(IfMatch.etag(version).formattedTag()),
                new Why("", Optional.empty()),
                staff));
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
        .param("order", "%s-%%".formatted(order))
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
