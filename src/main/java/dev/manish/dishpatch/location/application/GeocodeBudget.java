package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.ratelimit.DatabaseBuckets;
import dev.manish.dishpatch.shared.ratelimit.InMemoryBuckets;
import dev.manish.dishpatch.shared.ratelimit.RateLimitBuckets;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The daily Google geocoding budgets of the public delivery check (KAN-266): one per restaurant and
 * one for the platform, so anonymous address checks cannot run up the Google bill. Only the public
 * check spends them; checkout and staff lookups are never refused by a budget, so a spent budget
 * cannot stop an order. Stored answers never reach here and stay free.
 *
 * <p>A third budget counts per client address, on every route a visitor can make look an address up
 * by, checkout included (KAN-167). It bounds what one visitor can cost, and one visitor who reaches
 * it stops only themselves. A quota on the key in the Google Cloud console is the backstop against
 * many addresses at once.
 *
 * <p>Bucket4j token buckets, refilled once a day and kept in the database: instances share them,
 * and a restart does not refill a spent one (KAN-294).
 */
@Component
public class GeocodeBudget {

  private static final Duration DAY = Duration.ofDays(1);

  private final MapsProperties properties;
  private final RateLimitBuckets buckets;

  /**
   * Creates budgets counted in this instance's memory.
   *
   * @param properties the daily budgets
   */
  GeocodeBudget(MapsProperties properties) {
    this(properties, new InMemoryBuckets(DAY));
  }

  /**
   * Creates the budgets.
   *
   * @param properties the daily budgets
   * @param buckets keeps the counts
   */
  @Autowired
  public GeocodeBudget(MapsProperties properties, DatabaseBuckets buckets) {
    this(properties, (RateLimitBuckets) buckets);
  }

  private GeocodeBudget(MapsProperties properties, RateLimitBuckets buckets) {
    this.properties = properties;
    this.buckets = buckets;
  }

  /**
   * Spends one lookup from a client address's budget.
   *
   * @param client the client address
   * @throws DomainException with {@code MAPS_BUDGET_EXHAUSTED} when it is spent
   */
  public void spendForClient(String client) {
    if (!client(client).tryConsume(1)) {
      throw exhausted();
    }
  }

  /**
   * Gives a client address back a lookup that Google never answered.
   *
   * @param client the client address
   */
  public void giveBackToClient(String client) {
    client(client).addTokens(1);
  }

  /**
   * Spends one lookup from the restaurant's budget and the platform's.
   *
   * @param tenantId the restaurant
   * @throws DomainException with {@code MAPS_BUDGET_EXHAUSTED} when either is spent; nothing is
   *     spent then
   */
  public void spend(UUID tenantId) {
    Bucket tenant = tenant(tenantId);
    if (!tenant.tryConsume(1)) {
      throw exhausted();
    }
    if (!platform().tryConsume(1)) {
      tenant.addTokens(1);
      throw exhausted();
    }
  }

  /**
   * Gives back a lookup that Google never answered, so an outage does not use up the day.
   *
   * @param tenantId the restaurant
   */
  public void giveBack(UUID tenantId) {
    tenant(tenantId).addTokens(1);
    platform().addTokens(1);
  }

  private Bucket client(String address) {
    return daily("ip:%s".formatted(address), properties.dailyClientBudget());
  }

  private Bucket tenant(UUID tenantId) {
    return daily("tenant:%s".formatted(tenantId), properties.dailyTenantBudget());
  }

  private Bucket platform() {
    return daily("platform", properties.dailyGlobalBudget());
  }

  private Bucket daily(String key, int lookups) {
    return buckets.bucket(
        "geocoding|%s".formatted(key),
        Bandwidth.builder().capacity(lookups).refillIntervally(lookups, DAY).build());
  }

  private static DomainException exhausted() {
    return new DomainException(
        LocationErrorCode.MAPS_BUDGET_EXHAUSTED,
        "Today's address-lookup budget is spent; send a point instead or try tomorrow");
  }
}
