package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static dev.manish.dishpatch.support.Mailbox.html;
import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The email about a refund over real HTTP and SMTP, with Stripe's API stubbed: one per refund, also
 * when Stripe reports it again, and one for a cancelled order and its refund, whichever comes
 * first.
 */
class OrderRefundEmailE2eIT extends ApiE2eTest {

  private static final Duration WAIT = Duration.ofSeconds(60);

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private OrderStatuses statuses;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID location;
  private StaffMember owner;
  private ApiSession ownerSession;
  private String customerEmail;
  private String intent;
  private String stripeRefund;
  private String number;
  private UUID order;

  @BeforeEach
  void paidOnlineOrder() {
    tenant = newTenant();
    location = stripeAccounts.saveLocation(tenant);
    String ownerEmail = newEmail();
    owner = StaffMember.owner(saveUser(tenant, ownerEmail, Role.OWNER).getId());
    ownerSession = browser(tenant);
    ownerSession.signIn(ownerEmail, PASSWORD);
    customerEmail = newEmail();
    UUID customer = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    number = "RF-%s".formatted(TestData.hex(8));
    order =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, number));
    intent = "pi_%s".formatted(TestData.hex(24));
    stripeOrders.paid(tenant, order, intent);
    stripeRefund = "re_%s".formatted(TestData.hex(24));
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(intent)))
            .willReturn(
                json(
                    """
                    {"id":"%s","object":"payment_intent","amount":250,"currency":"usd",\
                    "status":"succeeded","metadata":{},"latest_charge":{"id":"ch_1",\
                    "object":"charge","payment_method_details":{"type":"card","card":\
                    {"brand":"visa","last4":"4242"}}}}\
                    """
                        .formatted(intent))));
  }

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void partRefund_isEmailedOnce_evenWhenStripeReportsItAgain() {
    stubRefund(100);
    refund(Map.of("kind", "AMOUNT", "amount", "1.00", "reason", "Cold food"));

    MimeMessage told = mailbox().await("Refund for order %s".formatted(number), customerEmail);
    assertThat(text(told))
        .contains(
            "refunded part of your order %s.".formatted(number),
            "Refund: $1.00",
            "Refunded to: Visa ending in 4242",
            "Order total: $2.50",
            "Refunds can take 5-10 business days to show up in your account.")
        .doesNotContain("Cold food", "Refunded in total");
    assertThat(html(told)).contains(number, "Visa ending in 4242");

    StripeStub.deliverFrom(
            browser(tenant),
            location,
            """
            {"id":"evt_%s","object":"event","type":"refund.updated","data":{"object":\
            {"id":"%s","object":"refund","status":"succeeded","payment_intent":"%s",\
            "charge":"ch_1","amount":100,"currency":"usd","metadata":{}}}}\
            """
                .formatted(TestData.hex(24), stripeRefund, intent))
        .expectStatus()
        .isOk();
    await().atMost(WAIT).until(() -> eventsLeft() == 0);
    assertThat(subjects()).containsExactly("Refund for order %s".formatted(number));
    assertThat(waitingEmails()).isZero();
  }

  @Test
  void cancelledOrder_thatIsThenRefunded_getsOneEmail() {
    stubRefund(250);

    cancel(1);

    assertThat(text(toldOfBoth()))
        .contains(
            "cancelled your order %s and refunded it in full.".formatted(number),
            "Refund: $2.50",
            "Refunded to: Visa ending in 4242");
    assertOnlyBothTold();
  }

  @Test
  void refundedOrder_thatIsThenCancelled_getsOneEmail() {
    stubRefund(250);
    refund(Map.of("kind", "FULL", "reason", "Sold out"));
    await().atMost(WAIT).until(() -> "REFUNDED".equals(orders("payment_status")));
    assertThat(subjects()).isEmpty();

    cancel(Long.parseLong(orders("version")));

    assertThat(text(toldOfBoth())).contains("cancelled your order %s".formatted(number));
    assertOnlyBothTold();
  }

  @Test
  void fullRefund_withNoCancellation_isToldOnceItsWaitIsOver() {
    stubRefund(250);
    refund(Map.of("kind", "FULL", "reason", "Cold food"));
    await().atMost(WAIT).until(() -> waitingEmails() == 1);

    JdbcClient.create(dataSource)
        .sql(
            """
            update scheduled_tasks set execution_time = now()
            where task_name = 'notification-order-refund'
              and task_instance in (select id::text from refunds where order_id = ?)
            """)
        .param(order)
        .update();

    MimeMessage told = mailbox().await("Refund for order %s".formatted(number), customerEmail);
    assertThat(text(told)).contains("refunded your order %s in full.".formatted(number));
    await().atMost(WAIT).until(() -> waitingEmails() == 0);
    assertThat(subjects()).containsExactly("Refund for order %s".formatted(number));
  }

  private MimeMessage toldOfBoth() {
    return mailbox()
        .await("Your order %s is cancelled and refunded".formatted(number), customerEmail);
  }

  private void assertOnlyBothTold() {
    await().atMost(WAIT).until(() -> waitingEmails() == 0);
    assertThat(subjects())
        .containsExactly("Your order %s is cancelled and refunded".formatted(number));
  }

  private void cancel(long version) {
    TwoTenants.as(
        tenant,
        () ->
            statuses.changeByStaff(
                order,
                OrderStatus.CANCELLED,
                IfMatch.require(IfMatch.etag(version).formattedTag()),
                new Why("", Optional.empty()),
                owner));
  }

  private void refund(Map<String, String> body) {
    ownerSession
        .send(
            HttpMethod.POST,
            "/api/v1/orders/%s/refunds".formatted(order),
            body,
            headers -> headers.set("Idempotency-Key", "key-1"))
        .expectStatus()
        .isAccepted();
  }

  private void stubRefund(int amount) {
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                json(
                    """
                    {"id":"%s","object":"refund","amount":%d,"status":"succeeded"}\
                    """
                        .formatted(stripeRefund, amount))));
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private String orders(String column) {
    return JdbcClient.create(dataSource)
        .sql("select %s::text from orders where id = ?".formatted(column))
        .param(order)
        .query(String.class)
        .single();
  }

  private long eventsLeft() {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from integration_events where tenant_id = ? and status = 'RECEIVED'")
        .param(tenant.getId())
        .query(Long.class)
        .single();
  }

  /** Email tasks about the order or its refunds that did not run yet. */
  private long waitingEmails() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select count(*) from scheduled_tasks
            where task_name in ('notification-order-status', 'notification-order-refund')
              and (task_instance like ? or task_instance in
                (select id::text from refunds where order_id = ?))
            """)
        .params("%s-%%".formatted(order), order)
        .query(Long.class)
        .single();
  }

  private List<String> subjects() {
    return Arrays.stream(smtp.getReceivedMessages())
        .map(message -> {
          try {
            return message.getSubject();
          } catch (jakarta.mail.MessagingException e) {
            throw new IllegalStateException(e);
          }
        })
        .filter(subject -> subject.contains(number))
        .toList();
  }
}
