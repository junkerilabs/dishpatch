package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GiftCardTest {

  private static final Instant NOW = Instant.parse("2027-01-01T18:00:00Z");

  private final GiftCard card =
      new GiftCard(
          UUID.randomUUID(),
          new GiftCard.StoredCode("hash", "encrypted", "C6WN"),
          Currency.getInstance("USD"),
          " Mom ");

  @Test
  void newCard_isEmptyAndNamesItsGuest() {
    assertThat(card.getBalance()).isEqualTo(usd("0.00"));
    assertThat(card.getRecipient()).contains("Mom");
    assertThat(card.getBlockedAt()).isEmpty();
  }

  @Test
  void take_neverGoesBelowZero() {
    card.add(usd("20.00"));
    card.take(usd("12.50"));
    assertThat(card.getBalance()).isEqualTo(usd("7.50"));
    assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> card.take(usd("7.51")));
    assertThat(card.getBalance()).isEqualTo(usd("7.50"));
  }

  @Test
  void nothing_andAnotherCurrency_areRefused() {
    assertThatIllegalArgumentException().isThrownBy(() -> card.add(usd("0.00")));
    assertThatIllegalArgumentException().isThrownBy(() -> card.add(Money.of("5.00", "CAD")));
  }

  @Test
  void blocking_andBack_happenOnce() {
    assertThat(card.block(NOW)).isTrue();
    assertThat(card.block(NOW.plusSeconds(5))).isFalse();
    assertThat(card.getBlockedAt()).contains(NOW);
    assertThat(card.unblock()).isTrue();
    assertThat(card.unblock()).isFalse();
  }

  @Test
  void onlyBlockedCardWithNothingLeft_isReplaced() {
    card.add(usd("5.00"));
    card.block(NOW);
    assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> card.replacedBy(card));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
