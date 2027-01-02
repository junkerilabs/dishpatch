package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payout;
import dev.manish.dishpatch.payment.domain.PayoutEntry;
import dev.manish.dishpatch.payment.domain.PayoutStatus;
import dev.manish.dishpatch.payment.infrastructure.StripePayouts.AccountBalance;
import dev.manish.dishpatch.payment.infrastructure.StripePayouts.Entries;
import dev.manish.dishpatch.payment.infrastructure.StripePayouts.PayoutPage;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Payouts as Stripe answers them over HTTP, against an in-process stub of Stripe's API. */
class StripePayoutsTest {

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());
  private static final String PAYOUTS = "/v1/payouts";
  private static final String TRANSACTIONS = "/v1/balance_transactions";

  private final UUID location = UUID.randomUUID();
  private final StripePayouts payouts =
      new StripePayouts(
          new StripeClients(
              ConnectedAccounts.platform(STRIPE.baseUrl()),
              ConnectedAccounts.holding(
                  ConnectedAccounts.charging(location, ConnectedAccounts.ACCOUNT_ID)),
              mock(PaymentRepository.class)));

  @BeforeAll
  static void startStripe() {
    STRIPE.start();
  }

  @AfterAll
  static void stopStripe() {
    STRIPE.stop();
  }

  @BeforeEach
  void reset() {
    STRIPE.resetAll();
  }

  @Test
  void list_readsTheLocationsAccount_andShowsOnlyTheBanksNameAndLastFour() {
    STRIPE.stubFor(
        get(urlPathEqualTo(PAYOUTS))
            .willReturn(
                ok(
                    """
                    {"object":"list","has_more":true,"data":[%s,%s]}
                    """
                        .formatted(
                            payout(
                                "po_2",
                                "failed",
                                """
                                "failure_code":"account_closed",
                                "destination":{"id":"ba_1","object":"bank_account",
                                "bank_name":"CHASE","last4":"6789","routing_number":"110000000"},
                                """),
                            payout(
                                "po_1",
                                "in_transit",
                                """
                                "destination":{"id":"card_1","object":"card","brand":"Visa",
                                "last4":"4242"},
                                """)))));

    PayoutPage page = payouts.list(location, Optional.of("po_3"), 2);

    assertThat(page.hasMore()).isTrue();
    Payout failed = page.payouts().getFirst();
    assertThat(failed.id()).isEqualTo("po_2");
    assertThat(failed.amount()).isEqualTo(Money.of("2418.60", "USD"));
    assertThat(failed.arrivalDate()).isEqualTo(LocalDate.parse("2026-12-24"));
    assertThat(failed.status()).isEqualTo(PayoutStatus.FAILED);
    assertThat(failed.bank()).contains(new Payout.Bank("CHASE", "6789"));
    assertThat(failed.failure()).hasValueSatisfying(why -> assertThat(why).contains("is closed"));
    assertThat(failed.automatic()).isTrue();
    assertThat(page.payouts().getLast().bank()).contains(new Payout.Bank("Visa", "4242"));
    STRIPE.verify(
        getRequestedFor(urlPathEqualTo(PAYOUTS))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withQueryParam("starting_after", equalTo("po_3"))
            .withQueryParam("limit", equalTo("2")));
  }

  @Test
  void get_whenStripeKeepsTheBankPrivate_stillShowsThePayout() {
    STRIPE.stubFor(
        get(urlPathEqualTo(PAYOUTS + "/po_1"))
            .willReturn(error(403, "This key may not read external accounts", null)));
    STRIPE.stubFor(
        get(urlPathEqualTo(PAYOUTS + "/po_1"))
            .withQueryParam("expand[0]", absent())
            .willReturn(ok(payout("po_1", "paid", "\"destination\":\"ba_1\","))));

    Payout payout = payouts.get(location, "po_1");

    assertThat(payout.status()).isEqualTo(PayoutStatus.PAID);
    assertThat(payout.bank()).isEmpty();
    assertThat(payout.failure()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"pending, PENDING", "canceled, CANCELED", "something_new, PENDING"})
  void get_readsStripesStatus(String stripes, PayoutStatus expected) {
    STRIPE.stubFor(
        get(urlPathEqualTo(PAYOUTS + "/po_1")).willReturn(ok(payout("po_1", stripes, ""))));

    assertThat(payouts.get(location, "po_1").status()).isEqualTo(expected);
  }

  @Test
  void entries_followStripesPages_andLeaveOutThePayoutItself() {
    STRIPE.stubFor(
        get(urlPathEqualTo(TRANSACTIONS))
            .withQueryParam("payout", equalTo("po_1"))
            .withQueryParam("starting_after", absent())
            .willReturn(
                ok(
                    """
                    {"object":"list","has_more":true,"data":[%s,%s]}
                    """
                        .formatted(
                            transaction("txn_4", "payout", "po_1", -4021, 0),
                            transaction("txn_3", "charge", "ch_1", 4253, 246)))));
    STRIPE.stubFor(
        get(urlPathEqualTo(TRANSACTIONS))
            .withQueryParam("starting_after", equalTo("txn_3"))
            .willReturn(
                ok(
                    """
                    {"object":"list","has_more":false,"data":[%s]}
                    """
                        .formatted(transaction("txn_1", "refund", "re_1", -100, -2)))));

    Entries entries = payouts.entries(location, "po_1", 1000);

    assertThat(entries.hasMore()).isFalse();
    assertThat(entries.entries()).extracting(PayoutEntry::id).containsExactly("txn_3", "txn_1");
    PayoutEntry sale = entries.entries().getFirst();
    assertThat(sale.kind()).isEqualTo(PayoutEntry.Kind.SALE);
    assertThat(sale.sourceId()).contains("ch_1");
    assertThat(sale.amount()).isEqualTo(Money.of("42.53", "USD"));
    assertThat(sale.fee()).isEqualTo(Money.of("2.46", "USD"));
    assertThat(entries.entries().getLast().fee()).isEqualTo(Money.of("-0.02", "USD"));
    assertThat(payouts.entries(location, "po_1", 2).hasMore()).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "charge, SALE",
    "refund, REFUND",
    "refund_failure, REFUND",
    "dispute, DISPUTE",
    "dispute_reversal, DISPUTE",
    "fee, FEE",
    "network_cost, FEE",
    "other_adjustment, OTHER",
    ", OTHER"
  })
  void kind_groupsStripesCategories(String category, PayoutEntry.Kind expected) {
    assertThat(StripePayouts.kind(category)).isEqualTo(expected);
  }

  @Test
  void arrivingFrom_asksByArrivalDay_andForTheBank() {
    STRIPE.stubFor(
        get(urlPathEqualTo(PAYOUTS))
            .willReturn(
                ok(
                    """
                    {"object":"list","has_more":false,"data":[%s]}
                    """
                        .formatted(payout("po_1", "paid", "")))));

    assertThat(payouts.arrivingFrom(location, LocalDate.parse("2026-12-01"))).hasSize(1);
    STRIPE.verify(
        getRequestedFor(urlPathEqualTo(PAYOUTS))
            .withQueryParam("arrival_date[gte]", equalTo("1796083200"))
            .withQueryParam("expand[0]", equalTo("data.destination")));
  }

  @Test
  void balance_isPerCurrency() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/balance"))
            .willReturn(
                ok(
                    """
                    {"object":"balance","available":[{"amount":-50,"currency":"usd"}],
                     "pending":[{"amount":120635,"currency":"usd"}]}
                    """)));

    AccountBalance balance = payouts.balance(location);

    assertThat(balance.processing()).containsExactly(Money.of("1206.35", "USD"));
    assertThat(balance.available()).containsExactly(Money.of("-0.50", "USD"));
  }

  @Test
  void stripesErrors_areNotFoundOrProviderFailures() {
    STRIPE.stubFor(
        get(urlPathEqualTo(PAYOUTS + "/po_missing"))
            .willReturn(error(404, "No such payout", "resource_missing")));
    STRIPE.stubFor(get(urlPathEqualTo(PAYOUTS)).willReturn(error(500, "Down", null)));
    STRIPE.stubFor(get(urlPathEqualTo(TRANSACTIONS)).willReturn(error(500, "Down", null)));
    STRIPE.stubFor(get(urlPathEqualTo("/v1/balance")).willReturn(error(500, "Down", null)));

    assertRefused(() -> payouts.get(location, "po_missing"), PlatformErrorCode.NOT_FOUND);
    List<ThrowingCallable> reads =
        List.of(
            () -> payouts.list(location, Optional.empty(), 10),
            () -> payouts.arrivingFrom(location, LocalDate.EPOCH),
            () -> payouts.entries(location, "po_1", 100),
            () -> payouts.balance(location));
    reads.forEach(read -> assertRefused(read, PaymentErrorCode.PAYMENT_PROVIDER_FAILED));
    assertRefused(
        () -> payouts.balance(UUID.randomUUID()), PaymentErrorCode.PAYMENTS_NOT_CONFIGURED);
  }

  private static void assertRefused(ThrowingCallable read, Object code) {
    assertThatThrownBy(read)
        .isInstanceOfSatisfying(
            DomainException.class, e -> assertThat((Object) e.code()).isEqualTo(code));
  }

  private static String payout(String id, String status, String more) {
    String payout =
        """
        {"id":"%s","object":"payout","amount":241860,"currency":"usd","status":"%s",%s
         "arrival_date":1798070400,"automatic":true,"created":1797984000}
        """;
    return payout.formatted(id, status, more);
  }

  private static String transaction(
      String id, String category, String source, long amount, long fee) {
    String transaction =
        """
        {"id":"%s","object":"balance_transaction","reporting_category":"%s","source":"%s",
         "amount":%d,"fee":%d,"currency":"usd","created":1797984000}
        """;
    return transaction.formatted(id, category, source, amount, fee);
  }

  private static ResponseDefinitionBuilder ok(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private static ResponseDefinitionBuilder error(int status, String message, String code) {
    String error =
        """
        {"error":{"type":"invalid_request_error","message":"%s","code":"%s"}}
        """;
    return ok(error.formatted(message, code)).withStatus(status);
  }
}
