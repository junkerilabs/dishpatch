package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.payment.DrawerMovementKind;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DrawerSessionTest {

  private static final Instant NOW = Instant.parse("2026-12-20T15:00:00Z");
  private static final UUID STAFF = UUID.randomUUID();

  private final DrawerSession session =
      new DrawerSession(UUID.randomUUID(), UUID.randomUUID(), Money.of("100", "USD"), STAFF, NOW);

  /** Float, sales, refunds, pay-ins, pay-outs: what is expected. */
  @ParameterizedTest
  @CsvSource({"12.80, 1.50, 20, 15, 116.30", "0, 0, 0, 0, 100.00", "0, 110, 0, 0, -10.00"})
  void close_keepsWhatShouldBeInTheDrawer(
      BigDecimal sales, BigDecimal refunds, BigDecimal in, BigDecimal out, String expected) {
    session.close(
        new BigDecimal("99"), NOW, STAFF, null, figures(sales, refunds, in, out), BigDecimal.ZERO);

    assertThat(session.getExpected()).contains(Money.of(expected, "USD"));
    assertThat(session.getCounted()).contains(Money.of("99.00", "USD"));
    assertThat(session.getClosedAt()).contains(NOW);
    assertThat(session.getClosedBy()).contains(STAFF);
    assertThat(session.getCloseApprovedBy()).isEmpty();
  }

  @Test
  void close_happensOnce() {
    BigDecimal none = BigDecimal.ZERO;
    DrawerFigures figures = figures(none, none, none, none);
    session.close(none, NOW, STAFF, UUID.randomUUID(), figures, none);

    assertThatIllegalStateException()
        .isThrownBy(() -> session.close(none, NOW, STAFF, null, figures, none));
  }

  @ParameterizedTest
  @CsvSource({"PAY_IN, 0", "PAY_OUT, -1", "NO_SALE, 1"})
  void movement_carriesCashExactlyWhenItsKindDoes(DrawerMovementKind kind, BigDecimal amount) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new DrawerMovement(UUID.randomUUID(), kind, amount, "Ice", STAFF, null));
  }

  private static DrawerFigures figures(
      BigDecimal sales, BigDecimal refunds, BigDecimal in, BigDecimal out) {
    BigDecimal none = BigDecimal.ZERO;
    return new DrawerFigures(sales, 1, refunds, 1, in, out, 0, none, 0, none, 0);
  }
}
