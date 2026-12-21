package dev.manish.dishpatch.coupon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.shared.Money;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CouponCheckTest {

  private static final UUID ITEM = UUID.randomUUID();
  private static final UUID CATEGORY = UUID.randomUUID();

  @Test
  void subtotal_addsTheLineTotals() {
    CouponCheck check =
        new CouponCheck(
            "CODE",
            UUID.randomUUID(),
            Optional.empty(),
            true,
            List.of(line("9.50", "10.50", "USD"), line("2.50", "5.00", "USD")));

    assertThat(check.subtotal()).isEqualTo(Money.of("15.50", "USD"));
  }

  @Test
  void create_needsLinesInOneCurrency() {
    UUID location = UUID.randomUUID();
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new CouponCheck("CODE", location, Optional.empty(), true, List.of()));
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            new CouponCheck(
                "CODE",
                location,
                Optional.empty(),
                true,
                List.of(line("1.00", "1.00", "USD"), line("1.00", "1.00", "CAD"))));
  }

  @Test
  void line_needsPricesInOneCurrencyAndNotNegative() {
    assertThatIllegalArgumentException().isThrownBy(() -> line("1.00", "1.00", "USD", "CAD"));
    assertThatIllegalArgumentException().isThrownBy(() -> line("-1.00", "1.00", "USD"));
    assertThatIllegalArgumentException().isThrownBy(() -> line("1.00", "-1.00", "USD"));
  }

  private static CouponLine line(String base, String total, String currency) {
    return line(base, total, currency, currency);
  }

  private static CouponLine line(String base, String total, String baseCurrency, String currency) {
    return new CouponLine(ITEM, CATEGORY, Money.of(base, baseCurrency), Money.of(total, currency));
  }
}
