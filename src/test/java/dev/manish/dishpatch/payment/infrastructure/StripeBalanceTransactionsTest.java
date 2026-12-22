package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.stripe.model.BalanceTransaction;
import java.util.List;
import org.junit.jupiter.api.Test;

class StripeBalanceTransactionsTest {

  @Test
  void stripeFee_addsOnlyStripesOwnFees_neverTheApplicationFee() {
    assertThat(
            StripeBalanceTransactions.stripeFee(
                List.of(detail("stripe_fee", 146), detail("application_fee", 100))))
        .isEqualTo(146);
    assertThat(
            StripeBalanceTransactions.stripeFee(
                List.of(detail("stripe_fee", 146), detail("stripe_fee", 60), detail("tax", 5))))
        .isEqualTo(206);
    assertThat(StripeBalanceTransactions.stripeFee(List.of(detail("stripe_fee", null)))).isZero();
    assertThat(StripeBalanceTransactions.stripeFee(null)).isZero();
  }

  private static BalanceTransaction.FeeDetail detail(String type, Integer amount) {
    BalanceTransaction.FeeDetail detail = new BalanceTransaction.FeeDetail();
    detail.setType(type);
    detail.setAmount(amount == null ? null : amount.longValue());
    return detail;
  }
}
