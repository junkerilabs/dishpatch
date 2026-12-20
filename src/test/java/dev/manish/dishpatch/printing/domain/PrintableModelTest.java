package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class PrintableModelTest {

  @Test
  void item_zeroQuantity_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PrintableItem("Tea", 0, BigDecimal.ONE, List.of(), ""))
        .withMessageContaining("quantity");
  }

  @Test
  void dueInMinutes_zero_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> DueTime.inMinutes(0))
        .withMessageContaining("minutes");
  }

  @Test
  void receiptOptions_hiddenSections_areCopied() {
    EnumSet<ReceiptSection> hidden = EnumSet.of(ReceiptSection.TOTALS_BREAKDOWN);
    ReceiptOptions options = new ReceiptOptions("", "", false, false, hidden);

    hidden.add(ReceiptSection.PAYMENT_STAMP);

    assertThat(options.shows(ReceiptSection.TOTALS_BREAKDOWN)).isFalse();
    assertThat(options.shows(ReceiptSection.PAYMENT_STAMP)).isTrue();
  }
}
