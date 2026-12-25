package dev.manish.dishpatch.location.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.time.Duration;
import java.util.UUID;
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
 * <p>Bucket4j token buckets, refilled once a day. Known shortcut: they live in this instance's
 * memory, which is right for the single instance at go-live, and a restart refills them. With a
 * second instance, move them to Bucket4j's PostgreSQL proxy manager with the rate limits (KAN-294).
 */
@Component
public class GeocodeBudget {

  private static final Duration DAY = Duration.ofDays(1);

  /** Most restaurants kept at once; far above the number of restaurants at go-live. */
  private static final long MAX_TENANTS = 10_000;

  /** Most client addresses kept at once; the least recently used go first beyond this. */
  private static final long MAX_CLIENTS = 100_000;

  private final Cache<UUID, Bucket> tenants;
  private final Bucket platform;
  private final int perTenant;
  private final Cache<String, Bucket> clients;
  private final int perClient;

  /**
   * Creates the budgets.
   *
   * @param properties the daily budgets
   */
  public GeocodeBudget(MapsProperties properties) {
    this.perTenant = properties.dailyTenantBudget();
    this.platform = daily(properties.dailyGlobalBudget());
    // A bucket left alone for a day is full again, so dropping it then loses nothing.
    this.tenants = Caffeine.newBuilder().maximumSize(MAX_TENANTS).expireAfterAccess(DAY).build();
    this.perClient = properties.dailyClientBudget();
    this.clients = Caffeine.newBuilder().maximumSize(MAX_CLIENTS).expireAfterAccess(DAY).build();
  }

  /**
   * Spends one lookup from a client address's budget.
   *
   * @param client the client address
   * @throws DomainException with {@code MAPS_BUDGET_EXHAUSTED} when it is spent
   */
  public void spendForClient(String client) {
    if (!clients.get(client, ignored -> daily(perClient)).tryConsume(1)) {
      throw exhausted();
    }
  }

  /**
   * Gives a client address back a lookup that Google never answered.
   *
   * @param client the client address
   */
  public void giveBackToClient(String client) {
    Bucket bucket = clients.getIfPresent(client);
    if (bucket != null) {
      bucket.addTokens(1);
    }
  }

  /**
   * Spends one lookup from the restaurant's budget and the platform's.
   *
   * @param tenantId the restaurant
   * @throws DomainException with {@code MAPS_BUDGET_EXHAUSTED} when either is spent; nothing is
   *     spent then
   */
  public void spend(UUID tenantId) {
    Bucket tenant = tenants.get(tenantId, ignored -> daily(perTenant));
    if (!tenant.tryConsume(1)) {
      throw exhausted();
    }
    if (!platform.tryConsume(1)) {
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
    Bucket tenant = tenants.getIfPresent(tenantId);
    if (tenant != null) {
      tenant.addTokens(1);
    }
    platform.addTokens(1);
  }

  private static Bucket daily(int lookups) {
    return Bucket.builder()
        .addLimit(Bandwidth.builder().capacity(lookups).refillIntervally(lookups, DAY).build())
        .build();
  }

  private static DomainException exhausted() {
    return new DomainException(
        LocationErrorCode.MAPS_BUDGET_EXHAUSTED,
        "Today's address-lookup budget is spent; send a point instead or try tomorrow");
  }
}
