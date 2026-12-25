package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.payment.application.AbandonedOrderSweep;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.ScenarioColumns;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/**
 * The golden abandoned-order scenarios (KAN-108) against the database and a stubbed Stripe: the
 * sweep picks unpaid online orders past the 12-hour limit and cancels them, marks paid and starts
 * preparing the ones Stripe says succeeded, and leaves alone payments still going through.
 */
@RecordApplicationEvents
class AbandonedOrderE2eIT extends ApiE2eTest {

  private static final String ROWS = "/scenarios/order-states/abandoned-orders.csv";
  // A row's age is set this much short of its minutes, so a row at exactly the limit is
  // younger than it and a row one minute past is older. The sweep runs as at the same instant,
  // so the time the test takes doesn't move a row across the limit.
  private static final Duration SLACK = Duration.ofSeconds(30);

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private AbandonedOrderSweep sweep;
  @Autowired private DataSource dataSource;
  @Autowired private ApplicationEvents events;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @ParameterizedTest
  @CsvSource({
    "CATERING_PLACE, 31, CANCELLED",
    "CATERING_PLACE, 30, PENDING",
    "COUPON_USE, 31, CANCELLED",
    "NOTHING, 31, PENDING"
  })
  void unpaidOrderHoldingSomethingFromOthers_isClosedAfterHalfAnHour(
      String holding, int minutes, String status) {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID order =
        stripeOrders.save(
            tenant,
            cola ->
                OrderFixtures.customerPickupPaidOnline(
                    location, saveUser(tenant, newEmail(), Role.CUSTOMER).getId(), cola, "MS-1"));
    Instant now = Instant.now();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    jdbc.sql("update orders set placed_at = ? where id = ?")
        .params(Timestamp.from(now.minus(Duration.ofMinutes(minutes)).plus(SLACK)), order)
        .update();
    switch (holding) {
      case "CATERING_PLACE" ->
          jdbc.sql(
                  """
                  update orders set requested_time = placed_at + interval '9 days',
                    kitchen_at = placed_at + interval '9 days',
                    catering_date = cast(placed_at + interval '9 days' as date) where id = ?
                  """)
              .param(order)
              .update();
      case "COUPON_USE" ->
          jdbc.sql("update orders set coupon_id = ?, coupon_code = 'SAVE' where id = ?")
              .params(OrderFixtures.saveCoupon(jdbc, tenant.getId()), order)
              .update();
      default -> assertThat(holding).isEqualTo("NOTHING");
    }

    TwoTenants.as(tenant, () -> sweep.sweep(now));

    assertThat(
            jdbc.sql("select status from orders where id = ?")
                .param(order)
                .query(String.class)
                .single())
        .isEqualTo(status);
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = ROWS, numLinesToSkip = 1)
  void abandonedOrders(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(ROWS);
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    String status = upper(columns, row, "status");
    String paymentStatus = upper(columns, row, "payment_status");
    Instant now = Instant.now();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    jdbc.sql(
            """
            update orders set payment_method = ?, status = ?, payment_status = ?, placed_at = ?
            where id = ?
            """)
        .params(
            upper(columns, row, "payment_method"),
            status,
            paymentStatus,
            Timestamp.from(
                now.minus(Duration.ofMinutes(Long.parseLong(columns.get(row, "age_minutes"))))
                    .plus(SLACK)),
            order)
        .update();
    String provider = columns.get(row, "provider_payment_status");
    String intent = "pi_%s".formatted(TestData.hex(24));
    if (!"none".equals(provider)) {
      stripeOrders.started(
          tenant,
          order,
          intent,
          "PAID".equals(paymentStatus)
              ? PaymentStatus.SUCCEEDED
              : PaymentStatus.REQUIRES_PAYMENT_METHOD);
      stubIntent(tenant, location, order, intent, provider);
    }

    TwoTenants.as(tenant, () -> sweep.sweep(now));

    Map<String, Object> after =
        jdbc.sql("select status, payment_status from orders where id = ?")
            .param(order)
            .query()
            .singleRow();
    String outcome = columns.get(row, "outcome");
    if (!"PAID_AND_PREPARING".equals(outcome)) {
      // No payment, so no card confirmation.
      assertThat(paidEvents(order)).isZero();
    }
    switch (outcome) {
      case "CANCELLED" -> {
        assertThat(after).containsEntry("status", "CANCELLED");
        stripeApi.verify(
            "none".equals(provider) ? 0 : 1,
            postRequestedFor(urlPathEqualTo(cancelPath(intent)))
                .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location))));
      }
      // The payment is verified with Stripe and recorded, and the order goes straight to
      // preparing (product owner, Dec 20), as in the legacy job. The card confirmation waits for
      // OrderPaid, published once; a second run changes nothing.
      case "PAID_AND_PREPARING" -> {
        assertThat(after)
            .containsEntry("payment_status", "PAID")
            .containsEntry("status", "PREPARING");
        assertThat(paidEvents(order)).isOne();
        TwoTenants.as(tenant, () -> sweep.sweep(now));
        assertThat(
                jdbc.sql("select status from orders where id = ?")
                    .param(order)
                    .query()
                    .singleValue())
            .isEqualTo("PREPARING");
        assertThat(paidEvents(order)).isOne();
        assertThat(
                events.stream(OrderStatusChanged.class)
                    .filter(change -> change.orderId().equals(order)))
            .singleElement()
            .extracting(OrderStatusChanged::to)
            .isEqualTo(OrderStatus.PREPARING);
      }
      default -> {
        assertThat(after)
            .containsEntry("status", status)
            .containsEntry("payment_status", paymentStatus);
        stripeApi.verify(0, postRequestedFor(urlPathEqualTo(cancelPath(intent))));
      }
    }
  }

  @Test
  void stuckOrders_areDeferredWithBackoff_soTheyLeaveTheBatch() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    Instant now = Instant.now();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    jdbc.sql("update orders set placed_at = ? where id = ?")
        .params(Timestamp.from(now.minus(Duration.ofHours(13))), order)
        .update();
    // A succeeded payment that didn't match the order was flagged: the sweep leaves it for staff.
    stripeOrders.started(
        tenant, order, "pi_%s".formatted(TestData.hex(24)), PaymentStatus.SUCCEEDED);
    jdbc.sql("update payments set flag_reason = ?, flagged_at = ? where order_id = ?")
        .params("Another amount was paid", Timestamp.from(now), order)
        .update();

    var first = TwoTenants.as(tenant, () -> sweep.sweep(now));
    assertThat(first).containsEntry(AbandonedOrderSweep.Outcome.LEFT, 1);
    assertThat(
            jdbc.sql("select sweep_attempts from orders where id = ?")
                .param(order)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    assertThat(
            jdbc.sql("select sweep_next_check_at > ? from orders where id = ?")
                .params(Timestamp.from(now), order)
                .query(Boolean.class)
                .single())
        .isTrue();

    // Not due again at the same instant, so it cannot fill the next batch (KAN-258): the due
    // query skips it before the batch limit, and a newer abandoned order is reached instead.
    UUID newer =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-2"));
    jdbc.sql("update orders set placed_at = ? where id = ?")
        .params(Timestamp.from(now.minus(Duration.ofHours(12).plusMinutes(1))), newer)
        .update();
    var second = TwoTenants.as(tenant, () -> sweep.sweep(now));
    assertThat(second).containsExactly(Map.entry(AbandonedOrderSweep.Outcome.CANCELLED, 1));
    assertThat(
            jdbc.sql("select status from orders where id = ?")
                .param(newer)
                .query(String.class)
                .single())
        .isEqualTo("CANCELLED");
  }

  private long paidEvents(UUID order) {
    return events.stream(OrderPaid.class).filter(paid -> paid.orderId().equals(order)).count();
  }

  /** The payment row says it succeeded, but nothing settled its order (KAN-334). */
  @Test
  void aSuccessSavedWithoutSettlingItsOrder_isRecovered() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    String intent = "pi_%s".formatted(TestData.hex(24));
    stripeOrders.started(tenant, order, intent, PaymentStatus.SUCCEEDED);
    stubIntent(tenant, location, order, intent, "succeeded");

    TwoTenants.as(tenant, () -> sweep.sweep(Instant.now().plus(Duration.ofHours(13))));

    assertThat(
            JdbcClient.create(dataSource)
                .sql("select status, payment_status from orders where id = ?")
                .param(order)
                .query()
                .singleRow())
        .containsEntry("payment_status", "PAID")
        .containsEntry("status", "PREPARING");
    assertThat(paidEvents(order)).isOne();
  }

  private void stubIntent(Tenant tenant, UUID location, UUID order, String intent, String status) {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(intent)))
            .willReturn(json(intentBody(tenant, location, order, intent, status))));
    stripeApi.stubFor(
        post(urlPathEqualTo(cancelPath(intent)))
            .willReturn(json(intentBody(tenant, location, order, intent, "canceled"))));
  }

  private static String intentBody(
      Tenant tenant, UUID location, UUID order, String intent, String status) {
    String body =
        """
        {"id":"%s","object":"payment_intent","amount":250,"currency":"usd","status":"%s",\
        "metadata":{"tenantId":"%s","orderId":"%s","locationId":"%s"}}\
        """;
    return body.formatted(intent, status, tenant.getId(), order, location);
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private static String cancelPath(String intent) {
    return "/v1/payment_intents/%s/cancel".formatted(intent);
  }

  private static String upper(ScenarioColumns columns, ArgumentsAccessor row, String column) {
    return columns.get(row, column).toUpperCase(Locale.ROOT);
  }
}
