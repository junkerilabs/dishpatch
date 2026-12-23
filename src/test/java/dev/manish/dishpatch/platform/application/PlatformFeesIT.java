package dev.manish.dishpatch.platform.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.platform.FeeSchedules.FeeTier;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTiers;
import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads the fee tiers and processing rates in effect from the real schema (KAN-216). Rows that
 * started in the past are inserted directly, since the service never backdates one. Each test uses
 * a currency of its own, because these tables are shared by every tenant.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class PlatformFeesIT {

  private static final Instant JAN = Instant.parse("2025-01-01T00:00:00Z");
  private static final Instant JUN = Instant.parse("2025-06-01T00:00:00Z");

  @Autowired private PlatformFees fees;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;

  @BeforeEach
  void connect() {
    jdbc = JdbcClient.create(dataSource);
  }

  @Test
  void dishpatchFee_comesFromTheTierCoveringTheFoodSubtotal_atEachBoundary() {
    String currency = "NZD";
    clear(currency);
    tier(currency, JAN, "0.00", "0.50");
    tier(currency, JAN, "25.00", "1.00");
    tier(currency, JAN, "75.00", "1.50");

    assertThat(feeFor("0.01", currency)).isEqualTo(money("0.50", currency));
    assertThat(feeFor("24.99", currency)).isEqualTo(money("0.50", currency));
    assertThat(feeFor("25.00", currency)).isEqualTo(money("1.00", currency));
    assertThat(feeFor("74.99", currency)).isEqualTo(money("1.00", currency));
    assertThat(feeFor("75.00", currency)).isEqualTo(money("1.50", currency));
  }

  @Test
  void dishpatchFee_usesTheScheduleInEffectAtTheTime_andIsZeroBelowEveryThreshold() {
    String currency = "SEK";
    clear(currency);
    tier(currency, JAN, "10.00", "1.00");
    tier(currency, JUN, "20.00", "2.00");

    assertThat(fees.tierFee(money("15.00", currency), JAN.plusSeconds(60)))
        .isEqualTo(money("1.00", currency));
    assertThat(fees.tierFee(money("15.00", currency), JUN)).isEqualTo(money("0.00", currency));
    assertThat(fees.tierFee(money("25.00", currency), JUN)).isEqualTo(money("2.00", currency));
    assertNotConfigured(() -> fees.tierFee(money("15.00", currency), JAN.minusSeconds(1)));
  }

  @Test
  void seededSchedule_chargesOneFlatDollar_forEveryOrderSize() {
    Instant now = Instant.parse("2026-12-21T12:00:00Z");

    for (String foodSubtotal : List.of("0.01", "9.99", "40.00", "10000.00")) {
      assertThat(fees.tierFee(money(foodSubtotal, "USD"), now)).isEqualTo(money("1.00", "USD"));
    }
  }

  @Test
  void feePolicy_cashAndZeroTotalOrders_oweNoDishpatchFee() {
    String currency = "NOK";
    clear(currency);
    tier(currency, JAN, "0.00", "0.75");

    assertThat(fees.dishpatchFee(money("20.00", currency), money("21.60", currency), true, JUN))
        .isEqualTo(DishpatchFee.of(money("0.75", currency)));
    assertThat(
            fees.dishpatchFee(money("20.00", currency), money("21.60", currency), false, JUN)
                .noFee())
        .contains(DishpatchFee.NoFee.CASH);
    assertThat(
            fees.dishpatchFee(money("0.00", currency), money("0.00", currency), true, JUN).noFee())
        .contains(DishpatchFee.NoFee.ZERO_TOTAL);
  }

  @Test
  void locationTiers_replaceTheDefault_untilTheLocationGoesBack() {
    String currency = "HKD";
    clear(currency);
    TwoTenants tenants =
        TwoTenants.create(tenantRepository, "tiers-%s".formatted(UUID.randomUUID()));
    UUID tenantId = tenants.owner().getId();
    UUID location = TestLocations.insert(jdbc, tenantId);
    final UUID otherLocation = TestLocations.insert(jdbc, tenantId);
    final Instant sep = Instant.parse("2025-09-01T00:00:00Z");
    tier(currency, JAN, "0.00", "1.00");
    locationTier(currency, JUN, tenantId, location, "0.00", "0.50");
    locationTier(currency, JUN, tenantId, location, "25.00", "1.00");
    locationTier(currency, sep, tenantId, location, "0.00", null);

    assertThat(tierFeeAt(tenantId, location, "24.99", currency, JUN))
        .isEqualTo(money("0.50", currency));
    assertThat(tierFeeAt(tenantId, location, "25.00", currency, JUN))
        .isEqualTo(money("1.00", currency));
    assertThat(tierFeeAt(tenantId, location, "500.00", currency, JUN))
        .isEqualTo(money("1.00", currency));
    assertThat(tierFeeAt(tenantId, location, "10.00", currency, JAN))
        .isEqualTo(money("1.00", currency));
    assertThat(tierFeeAt(tenantId, otherLocation, "10.00", currency, JUN))
        .isEqualTo(money("1.00", currency));
    assertThat(tierFeeAt(tenantId, location, "10.00", currency, sep))
        .isEqualTo(money("1.00", currency));
    assertThat(fees.tierFee(money("10.00", currency), JUN)).isEqualTo(money("1.00", currency));

    FeeTiers own = fees.dishpatchFeeTiers(tenantId, location, Currency.getInstance(currency), JUN);
    assertThat(own.locationOwn()).isTrue();
    assertThat(own.tiers())
        .extracting(FeeTier::dishpatchFee)
        .containsExactly(money("0.50", currency), money("1.00", currency));
    assertThat(
            fees.dishpatchFeeTiers(tenantId, location, Currency.getInstance(currency), sep)
                .locationOwn())
        .isFalse();
  }

  @Test
  void processingFee_mostSpecificRowWins_thenTheLatest() {
    String currency = "DKK";
    clear(currency);
    TwoTenants tenants =
        TwoTenants.create(tenantRepository, "fees-%s".formatted(UUID.randomUUID()));
    UUID tenantId = tenants.owner().getId();
    UUID location = TestLocations.insert(jdbc, tenantId);
    final UUID otherLocation = TestLocations.insert(jdbc, tenantId);
    rate(currency, JAN, null, null, null, "0.02900", "0.30");
    rate(currency, JUN, null, null, null, "0.02800", "0.30");

    assertThat(feeAt(tenantId, location, "card", currency, JUN))
        .isEqualTo(fee("0.02800", "0.30", currency));
    assertThat(feeAt(tenantId, location, "card", currency, JAN))
        .isEqualTo(fee("0.02900", "0.30", currency));

    rate(currency, JAN, null, null, "card", "0.02700", "0.30");
    assertThat(feeAt(tenantId, location, "card", currency, JUN))
        .isEqualTo(fee("0.02700", "0.30", currency));
    assertThat(feeAt(tenantId, location, "link", currency, JUN))
        .isEqualTo(fee("0.02800", "0.30", currency));

    rate(currency, JAN, tenantId, location, null, "0.02500", "0.25");
    assertThat(feeAt(tenantId, location, "card", currency, JUN))
        .isEqualTo(fee("0.02500", "0.25", currency));

    rate(currency, JAN, tenantId, location, "card", "0.02400", "0.20");
    assertThat(feeAt(tenantId, location, "card", currency, JUN))
        .isEqualTo(fee("0.02400", "0.20", currency));
    assertThat(feeAt(tenantId, otherLocation, "card", currency, JUN))
        .isEqualTo(fee("0.02700", "0.30", currency));
    assertThat(feeAt(tenants.other().getId(), location, "card", currency, JUN))
        .isEqualTo(fee("0.02700", "0.30", currency));
  }

  @Test
  void processingFee_withNoRateStarted_isNotConfigured() {
    String currency = "CHF";
    clear(currency);

    assertNotConfigured(() -> feeAt(UUID.randomUUID(), UUID.randomUUID(), "card", currency, JUN));
  }

  private Money feeFor(String foodSubtotal, String currency) {
    return fees.tierFee(money(foodSubtotal, currency), JUN);
  }

  private ProcessingFee feeAt(
      UUID tenantId, UUID locationId, String method, String currency, Instant at) {
    return fees.processingFee(tenantId, locationId, method, Currency.getInstance(currency), at);
  }

  private void clear(String currency) {
    jdbc.sql("delete from platform_fee_tiers where currency = :currency")
        .param("currency", currency)
        .update();
    jdbc.sql("delete from processing_rates where currency = :currency")
        .param("currency", currency)
        .update();
  }

  private void tier(String currency, Instant start, String from, String fee) {
    jdbc.sql(
            """
            insert into platform_fee_tiers
                (id, currency, effective_from, food_subtotal_from, dishpatch_fee)
            values (:id, :currency, :start, :from, :fee)
            """)
        .param("id", UUID.randomUUID())
        .param("currency", currency)
        .param("start", start.atOffset(ZoneOffset.UTC))
        .param("from", new BigDecimal(from))
        .param("fee", new BigDecimal(fee))
        .update();
  }

  private Money tierFeeAt(
      UUID tenantId, UUID locationId, String foodSubtotal, String currency, Instant at) {
    return fees.tierFee(tenantId, locationId, money(foodSubtotal, currency), at);
  }

  private void locationTier(
      String currency, Instant start, UUID tenantId, UUID locationId, String from, String fee) {
    jdbc.sql(
            """
            insert into platform_fee_tiers
                (id, tenant_id, location_id, currency, effective_from, food_subtotal_from,
                 dishpatch_fee)
            values (:id, :tenantId, :locationId, :currency, :start, :from, :fee)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenantId)
        .param("locationId", locationId)
        .param("currency", currency)
        .param("start", start.atOffset(ZoneOffset.UTC))
        .param("from", new BigDecimal(from))
        .param("fee", fee == null ? null : new BigDecimal(fee))
        .update();
  }

  private void rate(
      String currency,
      Instant start,
      UUID tenantId,
      UUID locationId,
      String method,
      String rate,
      String fixedFee) {
    jdbc.sql(
            """
            insert into processing_rates
                (id, tenant_id, location_id, payment_method, currency, effective_from, rate,
                 fixed_fee)
            values (:id, :tenantId, :locationId, :method, :currency, :start, :rate, :fixedFee)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenantId)
        .param("locationId", locationId)
        .param("method", method)
        .param("currency", currency)
        .param("start", start.atOffset(ZoneOffset.UTC))
        .param("rate", new BigDecimal(rate))
        .param("fixedFee", new BigDecimal(fixedFee))
        .update();
  }

  private static ProcessingFee fee(String rate, String fixedFee, String currency) {
    return new ProcessingFee(new BigDecimal(rate), money(fixedFee, currency));
  }

  private static Money money(String amount, String currency) {
    return Money.of(amount, currency);
  }

  private static void assertNotConfigured(Runnable lookup) {
    assertThatThrownBy(lookup::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            refused ->
                assertThat(refused.code()).isEqualTo(PlatformFeeErrorCode.FEES_NOT_CONFIGURED));
  }
}
