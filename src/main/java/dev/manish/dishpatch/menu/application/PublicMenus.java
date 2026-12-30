package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicItem;
import dev.manish.dishpatch.menu.application.PublicMenuLoader.Snapshot;
import dev.manish.dishpatch.menu.infrastructure.MenuItemSearch;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions.Revisions;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * The storefront's menu reads (KAN-86): a location's whole menu in one call, its catering menu
 * (KAN-302), and a search of the everyday items by name and tag. An unknown or archived location is
 * not found, never an empty menu (BR-002).
 *
 * <p>Built menus are kept in the {@value #CACHE} cache, one entry per tenant and location, and
 * dropped once a change to that menu commits. Each entry also remembers the menu revisions it was
 * built at, and a read checks them, so a menu changed on another instance is rebuilt too. A cached
 * read runs two queries: the location check and the revisions.
 *
 * <p>Each read runs in one repeatable-read transaction, so the revisions and the rows come from the
 * same snapshot and a menu is never tagged with revisions it does not match.
 */
@Service
public class PublicMenus {

  /** The cache of built menus, by tenant and location. */
  public static final String CACHE = "public-menus";

  /** The most items a search returns. */
  public static final int SEARCH_LIMIT = 50;

  private final Locations locations;
  private final MenuRevisions revisions;
  private final PublicMenuLoader loader;
  private final MenuItemSearch search;
  private final Cache cache;
  private final Clock clock;

  /**
   * Creates the reads.
   *
   * @param locations tells whether a location is active
   * @param revisions reads the menu revisions
   * @param loader builds a menu from its rows
   * @param search finds items by name and tag
   * @param caches holds the {@value #CACHE} cache
   * @param clock the time sold-out times are checked against
   */
  PublicMenus(
      Locations locations,
      MenuRevisions revisions,
      PublicMenuLoader loader,
      MenuItemSearch search,
      CacheManager caches,
      Clock clock) {
    this.locations = locations;
    this.revisions = revisions;
    this.loader = loader;
    this.search = search;
    this.cache = Objects.requireNonNull(caches.getCache(CACHE), "cache %s".formatted(CACHE));
    this.clock = clock;
  }

  /**
   * A location's menu now, with the tag of this version of it.
   *
   * @param locationId the location
   * @return the menu and its tag
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     active location
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public TaggedMenu read(UUID locationId) {
    Snapshot snapshot = snapshot(locationId);
    return new TaggedMenu(snapshot.menu(), snapshot.tag());
  }

  /**
   * What staff sell at a location now (KAN-367): its menu with the items it hides from the website.
   *
   * @param locationId the location
   * @return the menu and its tag
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     active location
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public TaggedMenu readForStaff(UUID locationId) {
    Snapshot snapshot = snapshot(locationId);
    return new TaggedMenu(snapshot.staffMenu(), snapshot.tag());
  }

  /**
   * A location's catering menu now (KAN-302), with the tag of this version of it.
   *
   * @param locationId the location
   * @return the menu and its tag
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     active location, or {@link MenuErrorCode#CATERING_NOT_OFFERED} when it takes no catering
   *     orders
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public TaggedMenu readCatering(UUID locationId) {
    Snapshot snapshot = snapshot(locationId);
    if (!locations.offersCatering(locationId)) {
      throw new DomainException(
          MenuErrorCode.CATERING_NOT_OFFERED, "The location takes no catering orders");
    }
    return new TaggedMenu(snapshot.cateringMenu(), snapshot.tag());
  }

  /**
   * The items a location shows whose name or tags have words starting with the words typed, best
   * match first, at most {@value #SEARCH_LIMIT}.
   *
   * @param locationId the location
   * @param text what the customer typed
   * @return the items as the menu shows them; none when the text holds no words
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     active location
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<PublicItem> search(UUID locationId, String text) {
    return matching(locationId, text, snapshot(locationId).menu());
  }

  /**
   * The same among what staff sell there, the items it hides from the website included (KAN-397).
   *
   * @param locationId the location
   * @param text what to look for
   * @return the items as {@link #readForStaff} has them; none when the text holds no words
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     active location
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<PublicItem> searchForStaff(UUID locationId, String text) {
    return matching(locationId, text, snapshot(locationId).staffMenu());
  }

  private List<PublicItem> matching(UUID locationId, String text, PublicMenu menu) {
    Map<UUID, PublicItem> shown =
        menu.categories().stream()
            .flatMap(category -> category.items().stream())
            .collect(Collectors.toMap(PublicItem::id, Function.identity()));
    // The index also holds items the location hides or whose category is archived; the menu
    // leaves those out, so they drop out here.
    return search.matching(locationId, text, SEARCH_LIMIT).stream()
        .map(shown::get)
        .filter(Objects::nonNull)
        .toList();
  }

  /**
   * Drops the cached menus a committed change touched: one location's, or for a change to the
   * brand-wide menu, every location's of the tenant.
   *
   * @param change the change
   */
  @TransactionalEventListener
  void evict(MenuChanged change) {
    // Menu changes run in a request or job bound to a tenant. Without one, the revision check on
    // the next read still rebuilds the menu.
    TenantContext.current()
        .ifPresent(tenant ->
            change
                .locationId()
                .ifPresentOrElse(
                    location -> cache.evict(new Key(tenant, location)), () -> evictAll(tenant)));
  }

  private void evictAll(UUID tenant) {
    if (cache.getNativeCache() instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> entries) {
      entries.asMap().keySet().removeIf(key -> key instanceof Key k && k.tenantId().equals(tenant));
    } else {
      cache.clear();
    }
  }

  private Snapshot snapshot(UUID locationId) {
    if (!locations.isActive(locationId)) {
      throw MenuAccess.notFound("No such location");
    }
    Revisions current = revisions.current(locationId);
    Instant now = clock.instant();
    Key key = new Key(TenantContext.require(), locationId);
    Snapshot cached = cache.get(key, Snapshot.class);
    if (cached != null && cached.holdsAt(current, now)) {
      return cached;
    }
    Snapshot built = loader.load(locationId, current, now);
    cache.put(key, built);
    return built;
  }

  /**
   * A menu and the tag of its version, for {@code ETag} and {@code If-None-Match}.
   *
   * @param menu the menu
   * @param tag the tag's value, without quotes
   */
  public record TaggedMenu(PublicMenu menu, String tag) {}

  /** A cache key: menus of two tenants never share an entry. */
  private record Key(UUID tenantId, UUID locationId) {}
}
