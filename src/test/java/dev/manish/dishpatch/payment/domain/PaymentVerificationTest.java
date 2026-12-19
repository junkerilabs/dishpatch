package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.shared.Money;
import java.util.Currency;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentVerificationTest {

  private static final Currency USD = Currency.getInstance("USD");

  private final UUID tenant = UUID.randomUUID();
  private final UUID orderId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final PayableOrder order =
      new PayableOrder(
          orderId,
          location,
          "MS-1",
          Optional.empty(),
          OrderStatus.PENDING,
          true,
          true,
          Money.of("12.50", "USD"));

  @Test
  void matchingReport_hasNoMismatches() {
    assertThat(PaymentVerification.mismatches(report(1250, USD, metadata()), order, tenant))
        .isEmpty();
  }

  @Test
  void amountAndCurrency_mustMatchTheStoredTotal() {
    assertThat(PaymentVerification.mismatches(report(1249, USD, metadata()), order, tenant))
        .containsExactly(PaymentMismatch.AMOUNT);
    assertThat(
            PaymentVerification.mismatches(
                report(1250, Currency.getInstance("EUR"), metadata()), order, tenant))
        .containsExactly(PaymentMismatch.CURRENCY);
  }

  @Test
  void metadata_mustNameThisOrderLocationAndRestaurant() {
    Map<String, String> other = metadata();
    other.put(PaymentVerification.ORDER_ID, UUID.randomUUID().toString());
    other.put(PaymentVerification.LOCATION_ID, UUID.randomUUID().toString());
    other.remove(PaymentVerification.TENANT_ID);

    assertThat(PaymentVerification.mismatches(report(1250, USD, other), order, tenant))
        .containsExactly(PaymentMismatch.ORDER, PaymentMismatch.TENANT, PaymentMismatch.LOCATION);
  }

  @Test
  void mismatches_readAsWordsForStaff() {
    assertThat(PaymentMismatch.AMOUNT.description())
        .isEqualTo("the amount paid differs from the order total");
  }

  private Map<String, String> metadata() {
    Map<String, String> metadata = new HashMap<>();
    metadata.put(PaymentVerification.TENANT_ID, tenant.toString());
    metadata.put(PaymentVerification.ORDER_ID, orderId.toString());
    metadata.put(PaymentVerification.LOCATION_ID, location.toString());
    return metadata;
  }

  private static ReportedPayment report(long amount, Currency currency, Map<String, String> meta) {
    return new ReportedPayment("pi_1", PaymentStatus.SUCCEEDED, amount, currency, meta);
  }
}
