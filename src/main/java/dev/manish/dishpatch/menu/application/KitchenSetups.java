package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.KitchenColor;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.KitchenRouting;
import dev.manish.dishpatch.menu.SpiceChoices;
import dev.manish.dishpatch.menu.domain.KitchenSetup;
import dev.manish.dishpatch.menu.domain.KitchenStation;
import dev.manish.dishpatch.menu.domain.StationAssignment;
import dev.manish.dishpatch.menu.domain.WordColor;
import dev.manish.dishpatch.menu.infrastructure.KitchenSetupRepository;
import dev.manish.dishpatch.menu.infrastructure.KitchenStationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository.MarkedItem;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.menu.infrastructure.StationAssignmentRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The stations of each location's kitchen, what each makes and when a ticket is late (KAN-369). A
 * manager reads the whole setup, changes it and saves it whole, so one version covers all of it.
 *
 * <p>What a removed station made goes to the station of its category, or to expo alone, unless the
 * same save gives it to another station. Tickets already in the kitchen stay as they are.
 */
@Service
public class KitchenSetups implements KitchenRouting {

  /** The most stations a kitchen has. */
  public static final int STATIONS_MAX = 30;

  /** The most words that color a comment. */
  public static final int COMMENT_WORDS_MAX = 20;

  /** When a ticket turns yellow and red until a manager chooses. */
  private static final LateAfter DEFAULT_LATE = new LateAfter(10, 20);

  private final KitchenSetupRepository setups;
  private final KitchenStationRepository stations;
  private final StationAssignmentRepository assignments;
  private final MenuCategoryRepository categories;
  private final MenuItemRepository items;
  private final ModifierGroupRepository groups;
  private final MenuAccess access;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  KitchenSetups(
      KitchenSetupRepository setups,
      KitchenStationRepository stations,
      StationAssignmentRepository assignments,
      MenuCategoryRepository categories,
      MenuItemRepository items,
      ModifierGroupRepository groups,
      MenuAccess access,
      ApplicationEventPublisher events,
      Clock clock) {
    this.setups = setups;
    this.stations = stations;
    this.assignments = assignments;
    this.categories = categories;
    this.items = items;
    this.groups = groups;
    this.access = access;
    this.events = events;
    this.clock = clock;
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, Station> stationsOf(UUID locationId, Map<UUID, UUID> categoryOf) {
    List<StationAssignment> found =
        assignments.findForItems(
            locationId, categoryOf.keySet(), new HashSet<>(categoryOf.values()));
    Map<UUID, Station> stationById =
        stationsAt(locationId).stream().collect(Collectors.toMap(Station::id, Function.identity()));
    // Item and category ids never meet, so one map holds both.
    Map<UUID, Station> stationOf = new HashMap<>();
    for (StationAssignment row : found) {
      stationOf.put(target(row), stationById.get(row.getStationId()));
    }
    Map<UUID, Station> routed = new HashMap<>();
    categoryOf.forEach((item, category) ->
        Optional.ofNullable(stationOf.get(item))
            .or(() -> Optional.ofNullable(stationOf.get(category)))
            .ifPresent(station -> routed.put(item, station)));
    return routed;
  }

  @Override
  @Transactional(readOnly = true)
  public List<Station> stationsAt(UUID locationId) {
    return active(locationId).stream()
        .map(station -> new Station(station.getId(), station.getName()))
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, Duration> earlyStartsAt(UUID locationId) {
    return active(locationId).stream()
        .filter(station -> station.getEarlyMinutes() > 0)
        .collect(
            Collectors.toMap(
                KitchenStation::getId, station -> Duration.ofMinutes(station.getEarlyMinutes())));
  }

  @Override
  @Transactional(readOnly = true)
  public boolean expoMarksReadyAt(UUID locationId) {
    return setups.findByLocationId(locationId).map(KitchenSetup::isExpoMarksReady).orElse(true);
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, KitchenMark> marksOf(Collection<UUID> itemIds) {
    return itemIds.isEmpty()
        ? Map.of()
        : items.findMarked(itemIds).stream()
            .collect(
                Collectors.toMap(
                    MarkedItem::id,
                    item -> KitchenMark.of(item.icon(), item.color(), item.slow())));
  }

  @Override
  @Transactional(readOnly = true)
  public SpiceChoices spiceChoices() {
    return SpiceChoices.of(groups.findSpicy());
  }

  /**
   * How a location's kitchen works.
   *
   * @param staff who asks: someone who works at the location, or a device paired to it
   * @param locationId the location
   * @return the stations and late times, with their version
   */
  @Transactional(readOnly = true)
  public Setup read(StaffMember staff, UUID locationId) {
    access.requireLocation(staff, locationId);
    return setup(locationId, setups.findByLocationId(locationId));
  }

  /**
   * Replaces how a location's kitchen works.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param late when a ticket is late
   * @param comments the colors of the comments, or empty to keep them as they are
   * @param expoMarksReady whether expo's bump makes an order ready, or empty to keep it as it is
   * @param wanted every station, in order; one that is left out is removed
   * @return the setup with its new version
   * @throws DomainException with {@link MenuErrorCode#KITCHEN_SETUP_INVALID} when two stations have
   *     one name or make the same thing, a word colors a comment twice, or the location has no such
   *     station, category or item; {@link PlatformErrorCode#PRECONDITION_FAILED} when the setup
   *     changed since the caller read it, or {@link PlatformErrorCode#STALE_VERSION} when another
   *     request saves it right now
   */
  @Transactional
  public Setup change(
      StaffMember staff,
      UUID locationId,
      IfMatch precondition,
      LateAfter late,
      Optional<CommentColors> comments,
      Optional<Boolean> expoMarksReady,
      List<StationPlan> wanted) {
    access.requireLocation(staff, locationId);
    Optional<KitchenSetup> stored = setups.findByLocationId(locationId);
    precondition.check(stored.map(KitchenSetups::tagVersion).orElse(0L));
    comments.ifPresent(KitchenSetups::check);
    check(locationId, wanted);
    Instant now = clock.instant();
    KitchenSetup setup = stored.orElseGet(() -> new KitchenSetup(locationId));
    setup.change(late.yellowMinutes(), late.redMinutes(), now);
    comments.ifPresent(colors -> setup.colorComments(colors.all(), colors.words()));
    expoMarksReady.ifPresent(setup::letExpoMarkReady);
    // Written first: two saves at once end here, before either touches a station.
    KitchenSetup saved =
        UniqueConstraints.save(
            () -> setups.saveAndFlush(setup),
            "uq_kitchen_setups_tenant_id_location_id",
            () ->
                new DomainException(
                    PlatformErrorCode.STALE_VERSION,
                    "Another request changed the kitchen. Read it again."));
    assign(locationId, save(locationId, wanted, now));
    events.publishEvent(
        new AuditEvent(
            "KITCHEN_SETUP_CHANGED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "location",
            locationId.toString()));
    return setup(locationId, Optional.of(saved));
  }

  private static void check(CommentColors comments) {
    Set<String> words = new HashSet<>();
    for (WordColor word : comments.words()) {
      if (!words.add(word.word().toLowerCase(Locale.ROOT))) {
        throw invalid("The word %s has two colors".formatted(word.word()));
      }
    }
  }

  /** Checks what one save asks for, against itself and against the location's menu. */
  private void check(UUID locationId, List<StationPlan> wanted) {
    Set<String> names = new HashSet<>();
    Set<UUID> categoryIds = new HashSet<>();
    Set<UUID> itemIds = new HashSet<>();
    for (StationPlan plan : wanted) {
      if (!names.add(plan.name().strip().toLowerCase(Locale.ROOT))) {
        throw invalid("Two stations are called %s".formatted(plan.name().strip()));
      }
      if (!plan.categoryIds().stream().allMatch(categoryIds::add)
          || !plan.itemIds().stream().allMatch(itemIds::add)) {
        throw invalid("A category or an item is made at one station only");
      }
    }
    if ((!categoryIds.isEmpty()
            && categories.countAt(locationId, categoryIds) != categoryIds.size())
        || (!itemIds.isEmpty() && items.countAt(locationId, itemIds) != itemIds.size())) {
      throw invalid("A category or an item is not on this location's menu");
    }
  }

  /** Saves the stations and answers which one makes each category and item. */
  private Map<UUID, StationAssignment> save(
      UUID locationId, List<StationPlan> wanted, Instant now) {
    Map<UUID, KitchenStation> left =
        active(locationId).stream()
            .collect(Collectors.toMap(KitchenStation::getId, Function.identity()));
    Map<UUID, StationAssignment> made = new HashMap<>();
    for (int i = 0; i < wanted.size(); i++) {
      StationPlan plan = wanted.get(i);
      KitchenStation station;
      if (plan.id().isEmpty()) {
        station = new KitchenStation(locationId, plan.name(), plan.color(), i);
      } else {
        station = left.remove(plan.id().get());
        if (station == null) {
          throw invalid("This location has no such station, or it was named twice");
        }
        station.change(plan.name(), plan.color(), i);
      }
      plan.earlyMinutes().ifPresent(station::startEarly);
      UUID stationId = stations.saveAndFlush(station).getId();
      plan.categoryIds()
          .forEach(id -> made.put(id, StationAssignment.ofCategory(locationId, stationId, id)));
      plan.itemIds()
          .forEach(id -> made.put(id, StationAssignment.ofItem(locationId, stationId, id)));
    }
    left.values()
        .forEach(removed -> {
          removed.archive(now);
          stations.saveAndFlush(removed);
        });
    return made;
  }

  /** Changes only the rows that differ, so nothing is deleted and written again. */
  private void assign(UUID locationId, Map<UUID, StationAssignment> made) {
    Map<UUID, StationAssignment> missing = new HashMap<>(made);
    for (StationAssignment row : rows(locationId)) {
      StationAssignment now = missing.remove(target(row));
      if (now == null) {
        assignments.delete(row);
      } else {
        row.moveTo(now.getStationId());
        assignments.save(row);
      }
    }
    missing.values().forEach(assignments::save);
    assignments.flush();
  }

  private Setup setup(UUID locationId, Optional<KitchenSetup> stored) {
    Map<UUID, List<UUID>> categoriesOf = new HashMap<>();
    Map<UUID, List<UUID>> itemsOf = new HashMap<>();
    for (StationAssignment row : rows(locationId)) {
      Map<UUID, List<UUID>> kind = row.getItemId().isPresent() ? itemsOf : categoriesOf;
      kind.computeIfAbsent(row.getStationId(), station -> new ArrayList<>()).add(target(row));
    }
    return new Setup(
        stored
            .map(setup -> new LateAfter(setup.getLateYellowMinutes(), setup.getLateRedMinutes()))
            .orElse(DEFAULT_LATE),
        stored
            .map(setup -> new CommentColors(setup.getCommentColor(), setup.getCommentWords()))
            .orElse(CommentColors.USUAL),
        stored.map(KitchenSetup::isExpoMarksReady).orElse(true),
        active(locationId).stream()
            .map(station ->
                new StationPlan(
                    Optional.of(station.getId()),
                    station.getName(),
                    station.getColor(),
                    Optional.of(station.getEarlyMinutes()),
                    categoriesOf.getOrDefault(station.getId(), List.of()),
                    itemsOf.getOrDefault(station.getId(), List.of())))
            .toList(),
        stored.map(KitchenSetups::tagVersion).orElse(0L));
  }

  private List<KitchenStation> active(UUID locationId) {
    return stations.findByLocationIdAndArchivedAtIsNullOrderBySortOrderAsc(locationId);
  }

  private List<StationAssignment> rows(UUID locationId) {
    return assignments.findByLocationIdOrderByCreatedAtAscIdAsc(locationId);
  }

  private static UUID target(StationAssignment row) {
    return row.getItemId().or(row::getCategoryId).orElseThrow();
  }

  // The defaults read as version 0, so a stored row counts from 1 and the two never share a tag.
  private static long tagVersion(KitchenSetup stored) {
    return stored.getVersion() + 1;
  }

  private static DomainException invalid(String detail) {
    return new DomainException(MenuErrorCode.KITCHEN_SETUP_INVALID, detail);
  }

  /**
   * How a kitchen works.
   *
   * @param late when a ticket is late
   * @param comments the colors of the comments under a dish
   * @param expoMarksReady whether expo's bump makes an order ready
   * @param stations the stations, in order; empty for a kitchen that has none
   * @param version the version that {@code If-Match} checks
   */
  public record Setup(
      LateAfter late,
      CommentColors comments,
      boolean expoMarksReady,
      List<StationPlan> stations,
      long version) {

    /** Copies the stations. */
    public Setup {
      stations = List.copyOf(stations);
    }
  }

  /**
   * How long a ticket may take before it is late.
   *
   * @param yellowMinutes the minutes until it turns yellow
   * @param redMinutes the minutes until it turns red
   */
  public record LateAfter(int yellowMinutes, int redMinutes) {}

  /**
   * The colors of the comments under a dish.
   *
   * @param all the color of a comment that nothing else colors, or empty for the usual one
   * @param words the words that color a comment, the first that fits winning
   */
  public record CommentColors(Optional<KitchenColor> all, List<WordColor> words) {

    /** What a kitchen shows until a manager chooses. */
    public static final CommentColors USUAL =
        new CommentColors(Optional.empty(), KitchenSetup.USUAL_WORDS);

    /** Copies the words. */
    public CommentColors {
      words = List.copyOf(words);
    }
  }

  /**
   * A station and what it makes.
   *
   * @param id its id, or empty for a new one
   * @param name its name
   * @param color its color, such as {@code #1f8a4c}
   * @param earlyMinutes how much sooner it starts an order for later with a dish that takes longer;
   *     empty to leave that as it is
   * @param categoryIds the categories it makes
   * @param itemIds the items it makes whatever their category
   */
  public record StationPlan(
      Optional<UUID> id,
      String name,
      String color,
      Optional<Integer> earlyMinutes,
      List<UUID> categoryIds,
      List<UUID> itemIds) {

    /** Copies the lists. */
    public StationPlan {
      categoryIds = List.copyOf(categoryIds);
      itemIds = List.copyOf(itemIds);
    }
  }
}
