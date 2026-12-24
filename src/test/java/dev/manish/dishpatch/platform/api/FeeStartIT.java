package dev.manish.dishpatch.platform.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.platform.FeeSchedules.FeeTier;
import dev.manish.dishpatch.platform.application.ActivityLog;
import dev.manish.dishpatch.platform.application.PlatformFees;
import dev.manish.dishpatch.platform.application.PlatformFees.RateChange;
import dev.manish.dishpatch.platform.application.PlatformFees.TierChange;
import dev.manish.dishpatch.platform.domain.ActivityEntry;
import dev.manish.dishpatch.platform.domain.ActivityEntry.ActorKind;
import dev.manish.dishpatch.platform.domain.ActivityFilter;
import dev.manish.dishpatch.platform.domain.PlatformFeeTier;
import dev.manish.dishpatch.platform.domain.ProcessingRate.LocationRef;
import dev.manish.dishpatch.platform.domain.ProcessingRate.RateScope;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A fee that takes effect on its date is in the activity log as the system's change (KAN-163). */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@Import(PostgresContainerConfiguration.class)
class FeeStartIT {

  private static final Duration SOON = Duration.ofSeconds(1);
  private static final Duration PATIENCE = Duration.ofSeconds(20);
  // No other test sets fees in this currency.
  private static final Currency CURRENCY = Currency.getInstance("ISK");
  private static final Currency USD = Currency.getInstance("USD");

  @Autowired private PlatformFees fees;
  @Autowired private ActivityLog log;
  @Autowired private TenantRepository tenants;
  @Autowired private DataSource dataSource;

  private final UUID operatorId = UUID.randomUUID();

  @Test
  void platformTierAndRate_areRecordedWhenTheyStart_andMovedOneIsNot() {
    Instant start = Instant.now().plus(SOON);
    PlatformFeeTier moved = fees.addTier(tier("5000", "300", start), operatorId);
    fees.changeTier(
        moved.getId(),
        IfMatch.require("\"0\""),
        tier("5000", "300", Instant.parse("2090-01-01T00:00:00Z")),
        operatorId);
    PlatformFeeTier started = fees.addTier(tier("2500", "100", start), operatorId);
    fees.addRate(
        new RateScope(Optional.empty(), Optional.of("card")),
        new RateChange(new ProcessingFee(new BigDecimal("0.029"), money("30")), Optional.of(start)),
        operatorId);

    assertThat(awaitSystem("PLATFORM_FEE_TIER_STARTED", started.getId().toString()).detail())
        .isEqualTo("Now 100 from 2500 ISK");
    await()
        .atMost(PATIENCE)
        .untilAsserted(() ->
            assertThat(system(null, "PROCESSING_RATE_STARTED"))
                .extracting(ActivityEntry::detail)
                .contains("Processing of card payments: now 2.9% + 30 ISK"));
    assertThat(system(null, "PLATFORM_FEE_TIER_STARTED"))
        .extracting(ActivityEntry::targetId)
        .doesNotContain(moved.getId().toString());
  }

  @Test
  void locationTable_startsInTheRestaurantsOwnLog() {
    JdbcClient jdbc = JdbcClient.create(dataSource);
    UUID tenantId = TwoTenants.create(tenants, "fee-start").owner().getId();
    UUID locationId = TestLocations.insert(jdbc, tenantId);

    fees.setLocationTiers(
        new LocationRef(tenantId, locationId),
        USD,
        Optional.of(Instant.now().plus(SOON)),
        List.of(
            new FeeTier(new Money(new BigDecimal("0.00"), USD), usd("0.50")),
            new FeeTier(usd("25.00"), usd("1.00"))),
        operatorId);

    await()
        .atMost(PATIENCE)
        .untilAsserted(() ->
            assertThat(system(tenantId, "LOCATION_FEE_TIERS_STARTED"))
                .singleElement()
                .satisfies(entry -> {
                  assertThat(entry.detail()).isEqualTo("Now 0.50 from 0.00, 1.00 from 25.00 USD");
                  assertThat(entry.targetId()).isEqualTo(locationId.toString());
                  assertThat(entry.actor().name()).isEqualTo("System");
                }));
  }

  private ActivityEntry awaitSystem(String action, String targetId) {
    return await()
        .atMost(PATIENCE)
        .until(
            () ->
                system(null, action).stream()
                    .filter(entry -> targetId.equals(entry.targetId()))
                    .findFirst(),
            Optional::isPresent)
        .orElseThrow();
  }

  private List<ActivityEntry> system(UUID tenantId, String action) {
    return log.newest(
        new ActivityFilter(tenantId, null, ActorKind.SYSTEM, action, null, null, null), 50);
  }

  private static TierChange tier(String from, String fee, Instant start) {
    return new TierChange(money(from), Optional.of(money(fee)), Optional.of(start));
  }

  private static Money money(String amount) {
    return new Money(new BigDecimal(amount), CURRENCY);
  }

  private static Money usd(String amount) {
    return new Money(new BigDecimal(amount), USD);
  }
}
