package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class OrderNumberFormatTest {

  private static final LocalDate DAY = LocalDate.of(2026, 12, 19);

  @Test
  void counting_isPrefixAndNumber() {
    assertThat(new OrderNumberFormat("MS-", false).format(1042, DAY)).isEqualTo("MS-1042");
  }

  @Test
  void dailyReset_addsTheLocalDate() {
    assertThat(new OrderNumberFormat("MS-", true).format(7, DAY)).isEqualTo("MS-261219-7");
  }

  @Test
  void badParts_areRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new OrderNumberFormat("MS-", false).format(0, DAY));
    assertThatNullPointerException().isThrownBy(() -> new OrderNumberFormat(null, false));
  }
}
