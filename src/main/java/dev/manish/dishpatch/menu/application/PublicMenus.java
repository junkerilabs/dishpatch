package dev.manish.dishpatch.menu.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.ChoiceRow;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.GroupRow;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.ItemRow;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.Revisions;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.Search;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * A location's menu as customers see it (KAN-86), read in a fixed number of statements and cached
 * per location. The cache key holds the menu's revision counters, which every menu change raises in
 * its own transaction, so an instance never serves a menu older than the database's even when
 * another instance made the change; a change seen here also drops the cached copies at once.
 */
@Service
public class PublicMenus {

  /** The longest search text accepted. */
  public static final int MAX_SEARCH = 100;

  private static final int MAX_CACHED_MENUS = 2_000;
  private static final Duration IDLE = Duration.ofHours(1);
  private static final Pattern WHITESPACE = Pattern.compile("\\s+");
  private static final Pattern NOT_A_WORD = Pattern.compile("[^\\p{L}\\p{N}]");

  private final PublicMenuQueries queries;
  private final LocationProfiles locations;
  private final Clock clock;
  private final Cache<Key, Menu> cache =
      Caffeine.newBuilder().maximumSize(MAX_CACHED_MENUS).expireAfterAccess(IDLE).build();

  /**
   * Creates the service.
   *
   * @param queries reads the menu
   * @param locations tells whether the location exists and is open for business
   * @param clock decides whether a sold-out item is back
   */
  PublicMenus(PublicMenuQueries queries, LocationProfiles locations, Clock clock) {
    this.queries = queries;
    this.locations = locations;
    this.clock = clock;
  }

  /**
   * The menu's version for a location, which changes with any change the menu reads from. Cheap
   * enough to answer a conditional request before reading the menu. Callers ask for it first, so it
   * is where an unknown location is refused.
   *
   * @param locationId the location
   * @return the version, as an entity tag value
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the restaurant has no
   *     such location or it was archived (BR-002)
   */
  @Transactional(readOnly = true)
  public String version(UUID locationId) {
    if (locations.find(locationId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    Revisions revisions = queries.revisions(locationId);
    return revisions.brand() + "-" + revisions.location();
  }

  /**
   * The location's whole menu, from the cache when its revisions have not moved. Sold-out items
   * whose time has passed read as available; a cached menu holds the stored state and the moment's
   * availability is worked out when it is served.
   *
   * @param locationId the location
   * @return the menu and its version
   */
  @Transactional(readOnly = true)
  public Menu menu(UUID locationId) {
    Revisions revisions = queries.revisions(locationId);
    Key key = new Key(TenantContext.require(), locationId, revisions.brand(), revisions.location());
    return cache
        .get(key, k -> build(locationId, k.version(), Optional.empty()))
        .at(clock.instant());
  }

  /**
   * The location's items that match a search, by words in their names or an exact tag, in their
   * categories. Searches are not cached.
   *
   * @param locationId the location
   * @param text what the customer typed
   * @return the matching part of the menu, empty when the text has no word to look for
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the restaurant has no
   *     such location or it was archived (BR-002)
   */
  @Transactional(readOnly = true)
  public Menu search(UUID locationId, String text) {
    String version = version(locationId);
    return searchFor(text)
        .map(search -> build(locationId, version, Optional.of(search)).at(clock.instant()))
        .orElseGet(() -> new Menu(version, List.of()));
  }

  /**
   * Drops the cached menus a committed change affects: one location's, or every location's of the
   * restaurant for a brand-wide change.
   *
   * @param change the change
   */
  @TransactionalEventListener
  void menuChanged(MenuChanged change) {
    UUID tenantId = TenantContext.require();
    cache
        .asMap()
        .keySet()
        .removeIf(key ->
            key.tenantId().equals(tenantId)
                && change.locationId().map(key.locationId()::equals).orElse(true));
  }

  /**
   * Turns what the customer typed into a search: each word a prefix that must appear in the name,
   * or the whole text as a tag. Characters with a meaning in full-text queries are dropped.
   *
   * @param text what the customer typed
   * @return the search, or empty when no word is left
   */
  static Optional<Search> searchFor(String text) {
    List<String> words =
        WHITESPACE
            .splitAsStream(text.toLowerCase(Locale.ROOT))
            .map(word -> NOT_A_WORD.matcher(word).replaceAll(""))
            .filter(word -> !word.isEmpty())
            .map(word -> word + ":*")
            .toList();
    if (words.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Search(String.join(" & ", words), text.strip()));
  }

  private Menu build(UUID locationId, String version, Optional<Search> search) {
    var categories = queries.categories(locationId);
    Set<UUID> shown =
        categories.stream().map(PublicMenuQueries.CategoryRow::id).collect(Collectors.toSet());
    Map<UUID, List<ItemRow>> itemsByCategory = new LinkedHashMap<>();
    for (ItemRow item : queries.items(locationId, search)) {
      if (shown.contains(item.categoryId()) && item.availability() != Availability.HIDDEN) {
        itemsByCategory.computeIfAbsent(item.categoryId(), id -> new ArrayList<>()).add(item);
      }
    }
    Map<UUID, List<Choice>> choicesByGroup = new LinkedHashMap<>();
    for (ChoiceRow choice : queries.choices(locationId)) {
      choicesByGroup
          .computeIfAbsent(choice.groupId(), id -> new ArrayList<>())
          .add(new Choice(choice.id(), choice.name(), choice.priceDelta(), choice.available()));
    }
    Map<UUID, List<Group>> groupsByItem = new LinkedHashMap<>();
    for (GroupRow group : queries.groups(locationId)) {
      groupsByItem
          .computeIfAbsent(group.itemId(), id -> new ArrayList<>())
          .add(
              new Group(
                  group.id(),
                  group.name(),
                  group.minChoices(),
                  Optional.ofNullable(group.maxChoices()),
                  List.copyOf(choicesByGroup.getOrDefault(group.id(), List.of()))));
    }
    List<Category> result = new ArrayList<>();
    for (var category : categories) {
      List<ItemRow> items = itemsByCategory.getOrDefault(category.id(), List.of());
      if (search.isPresent() && items.isEmpty()) {
        continue;
      }
      result.add(
          new Category(
              category.id(),
              category.name(),
              Optional.ofNullable(category.description()),
              items.stream()
                  .map(item ->
                      new Item(
                          item.id(),
                          item.name(),
                          Optional.ofNullable(item.description()),
                          item.price(),
                          List.copyOf(item.tags()),
                          Optional.ofNullable(item.imageUrl()),
                          item.availability(),
                          Optional.ofNullable(item.soldOutUntil()),
                          List.copyOf(groupsByItem.getOrDefault(item.id(), List.of()))))
                  .toList()));
    }
    return new Menu(version, List.copyOf(result));
  }

  private record Key(UUID tenantId, UUID locationId, long brand, long location) {

    String version() {
      return brand + "-" + location;
    }
  }

  /**
   * A location's menu.
   *
   * @param version the version the entity tag carries
   * @param categories the categories, in order, with their items
   */
  public record Menu(String version, List<Category> categories) {

    /**
     * The menu as it reads at a moment: sold-out items whose time has passed are available.
     *
     * @param now the moment
     * @return the menu
     */
    Menu at(Instant now) {
      return new Menu(
          version,
          categories.stream()
              .map(category ->
                  new Category(
                      category.id(),
                      category.name(),
                      category.description(),
                      category.items().stream().map(item -> item.at(now)).toList()))
              .toList());
    }
  }

  /**
   * A category.
   *
   * @param id the category
   * @param name its name
   * @param description its description
   * @param items its items customers can see, in order
   */
  public record Category(UUID id, String name, Optional<String> description, List<Item> items) {}

  /**
   * An item as customers see it at the location.
   *
   * @param id the item
   * @param name its name
   * @param description its description
   * @param price its price at the location
   * @param tags its tags
   * @param imageUrl its picture
   * @param availability available or sold out
   * @param soldOutUntil when a sold-out item comes back, when set
   * @param modifierGroups the groups of choices it offers, in order
   */
  public record Item(
      UUID id,
      String name,
      Optional<String> description,
      BigDecimal price,
      List<String> tags,
      Optional<String> imageUrl,
      Availability availability,
      Optional<Instant> soldOutUntil,
      List<Group> modifierGroups) {

    Item at(Instant now) {
      Availability current = availability.at(soldOutUntil.orElse(null), now);
      return new Item(
          id,
          name,
          description,
          price,
          tags,
          imageUrl,
          current,
          current == Availability.SOLD_OUT ? soldOutUntil : Optional.empty(),
          modifierGroups);
    }
  }

  /**
   * A group of choices an item offers.
   *
   * @param id the group
   * @param name its name
   * @param minChoices the fewest choices to make
   * @param maxChoices the most, when limited
   * @param choices its choices, in order
   */
  public record Group(
      UUID id, String name, int minChoices, Optional<Integer> maxChoices, List<Choice> choices) {}

  /**
   * One choice.
   *
   * @param id the choice
   * @param name its name
   * @param priceDelta what it adds to the unit price
   * @param available whether it can be chosen at the location now
   */
  public record Choice(UUID id, String name, BigDecimal priceDelta, boolean available) {}
}
