package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.DiningRooms;
import dev.manish.dishpatch.menu.domain.CourseCategory;
import dev.manish.dishpatch.menu.domain.DiningCourse;
import dev.manish.dishpatch.menu.domain.DiningSetup;
import dev.manish.dishpatch.menu.domain.DiningTable;
import dev.manish.dishpatch.menu.domain.DiningTable.Look;
import dev.manish.dishpatch.menu.domain.DiningTable.Place;
import dev.manish.dishpatch.menu.domain.DiningTable.PlanSize;
import dev.manish.dishpatch.menu.domain.DiningTable.Room;
import dev.manish.dishpatch.menu.domain.TableRules;
import dev.manish.dishpatch.menu.domain.TableShape;
import dev.manish.dishpatch.menu.infrastructure.CourseCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.DiningCourseRepository;
import dev.manish.dishpatch.menu.infrastructure.DiningSetupRepository;
import dev.manish.dishpatch.menu.infrastructure.DiningTableRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
 * The rooms, tables and courses of each location (KAN-485, KAN-486). A manager reads the whole
 * setup, changes it and saves it whole, so one version covers all of it. Until tables are turned on
 * a location's tills show none of it.
 */
@Service
public class DiningSetups implements DiningRooms {

  /** The most tables a location has, in all of its rooms. */
  public static final int TABLES_MAX = 300;

  /** The most courses a meal has. */
  public static final int COURSES_MAX = 15;

  private final DiningSetupRepository setups;
  private final DiningTableRepository tables;
  private final DiningCourseRepository courses;
  private final CourseCategoryRepository courseCategories;
  private final MenuCategoryRepository categories;
  private final MenuAccess access;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  DiningSetups(
      DiningSetupRepository setups,
      DiningTableRepository tables,
      DiningCourseRepository courses,
      CourseCategoryRepository courseCategories,
      MenuCategoryRepository categories,
      MenuAccess access,
      ApplicationEventPublisher events,
      Clock clock) {
    this.setups = setups;
    this.tables = tables;
    this.courses = courses;
    this.courseCategories = courseCategories;
    this.categories = categories;
    this.access = access;
    this.events = events;
    this.clock = clock;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Seat> table(UUID locationId, UUID tableId) {
    return tables
        .findByIdAndLocationId(tableId, locationId)
        .map(table -> new Seat(table.getId(), table.getName()));
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, Course> courses(UUID locationId, Collection<UUID> courseIds) {
    if (courseIds.isEmpty()) {
      return Map.of();
    }
    return courses.findByLocationIdAndIdIn(locationId, courseIds).stream()
        .map(course -> new Course(course.getId(), course.getName(), course.getSortOrder() + 1))
        .collect(Collectors.toMap(Course::id, Function.identity()));
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<ServiceChargeRule> serviceCharge(UUID locationId) {
    return setups
        .findByLocationId(locationId)
        .filter(DiningSetup::isTablesOn)
        .flatMap(DiningSetup::getServiceCharge);
  }

  /**
   * A location's rooms, tables and courses.
   *
   * @param staff who asks: someone who works at the location, or a device paired to it
   * @param locationId the location
   * @return the setup, with its version
   */
  @Transactional(readOnly = true)
  public Setup read(StaffMember staff, UUID locationId) {
    access.requireLocation(staff, locationId);
    return setup(locationId, setups.findByLocationId(locationId));
  }

  /**
   * Replaces a location's rooms, tables and courses. Orders keep the table and courses they have.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param plan the whole setup; a table or course that is left out is removed
   * @return the setup with its new version
   * @throws DomainException with {@link MenuErrorCode#DINING_SETUP_INVALID} when two tables or two
   *     courses have one name, a category is in two courses, or the location has no such table,
   *     course or category; {@link PlatformErrorCode#PRECONDITION_FAILED} when the setup changed
   *     since the caller read it, or {@link PlatformErrorCode#STALE_VERSION} when another request
   *     saves it right now
   */
  @Transactional
  public Setup change(StaffMember staff, UUID locationId, IfMatch precondition, Plan plan) {
    access.requireLocation(staff, locationId);
    Optional<DiningSetup> stored = setups.findByLocationId(locationId);
    precondition.check(stored.map(DiningSetups::tagVersion).orElse(0L));
    check(locationId, plan);
    Instant now = clock.instant();
    DiningSetup setup = stored.orElseGet(() -> new DiningSetup(locationId));
    setup.change(plan.tablesOn(), plan.serviceCharge(), plan.rules(), now);
    // Written first: two saves at once end here, before either touches a table.
    final DiningSetup saved =
        UniqueConstraints.save(
            () -> setups.saveAndFlush(setup),
            "uq_dining_setups_tenant_id_location_id",
            () ->
                new DomainException(
                    PlatformErrorCode.STALE_VERSION,
                    "Another request changed the tables. Read them again."));
    saveTables(locationId, plan.rooms(), now);
    assign(locationId, saveCourses(locationId, plan.courses(), now));
    events.publishEvent(
        new AuditEvent(
            "DINING_SETUP_CHANGED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "location",
            locationId.toString()));
    return setup(locationId, Optional.of(saved));
  }

  /** Checks what one save asks for, against itself and against the location's menu. */
  private void check(UUID locationId, Plan plan) {
    requireNamedOnce("rooms", plan.rooms().stream().map(RoomPlan::name).toList());
    requireNamedOnce(
        "tables",
        plan.rooms().stream()
            .flatMap(room -> room.tables().stream())
            .map(TablePlan::name)
            .toList());
    requireNamedOnce("courses", plan.courses().stream().map(CoursePlan::name).toList());
    Set<UUID> categoryIds = new HashSet<>();
    if (!plan.courses().stream()
        .flatMap(course -> course.categoryIds().stream())
        .allMatch(categoryIds::add)) {
      throw invalid("A category is served with one course only");
    }
    if (!categoryIds.isEmpty()
        && categories.countAt(locationId, categoryIds) != categoryIds.size()) {
      throw invalid("A category is not on this location's menu");
    }
  }

  private static void requireNamedOnce(String what, List<String> names) {
    Set<String> seen = new HashSet<>();
    for (String name : names) {
      if (!seen.add(name.strip().toLowerCase(Locale.ROOT))) {
        throw invalid("Two %s are called %s".formatted(what, name.strip()));
      }
    }
  }

  private void saveTables(UUID locationId, List<RoomPlan> rooms, Instant now) {
    Map<UUID, DiningTable> left =
        activeTables(locationId).stream()
            .collect(Collectors.toMap(DiningTable::getId, Function.identity()));
    int position = 0;
    for (RoomPlan room : rooms) {
      Room in = new Room(room.name(), room.size().orElseGet(() -> sizeNow(room, left)));
      for (TablePlan plan : room.tables()) {
        DiningTable table;
        if (plan.id().isEmpty()) {
          table =
              new DiningTable(
                  locationId, in, plan.name(), plan.seats(), plan.look(PlanSize.USUAL), position);
        } else {
          table = left.remove(plan.id().get());
          if (table == null) {
            throw invalid("This location has no such table, or it was named twice");
          }
          table.change(in, plan.name(), plan.seats(), plan.look(table.getLook().size()), position);
        }
        tables.saveAndFlush(table);
        position++;
      }
    }
    left.values()
        .forEach(removed -> {
          removed.archive(now);
          tables.saveAndFlush(removed);
        });
  }

  /** The size a room has when a save doesn't say, as one from an older admin. */
  private static PlanSize sizeNow(RoomPlan room, Map<UUID, DiningTable> stored) {
    return room.tables().stream()
        .flatMap(table -> table.id().stream())
        .filter(stored::containsKey)
        .findFirst()
        .map(id -> stored.get(id).getRoom().size())
        .orElse(PlanSize.USUAL);
  }

  /** Saves the courses and answers which one each category is served with. */
  private Map<UUID, UUID> saveCourses(UUID locationId, List<CoursePlan> wanted, Instant now) {
    Map<UUID, DiningCourse> left =
        activeCourses(locationId).stream()
            .collect(Collectors.toMap(DiningCourse::getId, Function.identity()));
    Map<UUID, UUID> courseOf = new HashMap<>();
    for (int i = 0; i < wanted.size(); i++) {
      CoursePlan plan = wanted.get(i);
      DiningCourse course;
      if (plan.id().isEmpty()) {
        course = new DiningCourse(locationId, plan.name(), i);
      } else {
        course = left.remove(plan.id().get());
        if (course == null) {
          throw invalid("This location has no such course, or it was named twice");
        }
        course.change(plan.name(), i);
      }
      UUID courseId = courses.saveAndFlush(course).getId();
      plan.categoryIds().forEach(category -> courseOf.put(category, courseId));
    }
    left.values()
        .forEach(removed -> {
          removed.archive(now);
          courses.saveAndFlush(removed);
        });
    return courseOf;
  }

  /** Changes only the rows that differ, so nothing is deleted and written again. */
  private void assign(UUID locationId, Map<UUID, UUID> courseOf) {
    Map<UUID, UUID> missing = new HashMap<>(courseOf);
    for (CourseCategory row : rows(locationId)) {
      UUID course = missing.remove(row.getCategoryId());
      if (course == null) {
        courseCategories.delete(row);
      } else {
        row.moveTo(course);
        courseCategories.save(row);
      }
    }
    missing.forEach((category, course) ->
        courseCategories.save(new CourseCategory(locationId, course, category)));
    courseCategories.flush();
  }

  private Setup setup(UUID locationId, Optional<DiningSetup> stored) {
    Map<String, List<DiningTable>> rooms =
        activeTables(locationId).stream()
            .collect(
                Collectors.groupingBy(
                    table -> table.getRoom().name(), LinkedHashMap::new, Collectors.toList()));
    Map<UUID, List<UUID>> categoriesOf =
        rows(locationId).stream()
            .collect(
                Collectors.groupingBy(
                    CourseCategory::getCourseId,
                    Collectors.mapping(CourseCategory::getCategoryId, Collectors.toList())));
    return new Setup(
        new Plan(
            stored.map(DiningSetup::isTablesOn).orElse(false),
            rooms.values().stream().map(RoomPlan::of).toList(),
            activeCourses(locationId).stream()
                .map(course ->
                    new CoursePlan(
                        Optional.of(course.getId()),
                        course.getName(),
                        categoriesOf.getOrDefault(course.getId(), List.of())))
                .toList(),
            stored.flatMap(DiningSetup::getServiceCharge),
            stored.map(DiningSetup::getRules).orElse(TableRules.DEFAULT)),
        stored.map(DiningSetups::tagVersion).orElse(0L));
  }

  private List<DiningTable> activeTables(UUID locationId) {
    return tables.findByLocationIdAndArchivedAtIsNullOrderBySortOrderAsc(locationId);
  }

  private List<DiningCourse> activeCourses(UUID locationId) {
    return courses.findByLocationIdAndArchivedAtIsNullOrderBySortOrderAsc(locationId);
  }

  private List<CourseCategory> rows(UUID locationId) {
    return courseCategories.findByLocationIdOrderByCreatedAtAscIdAsc(locationId);
  }

  // The defaults read as version 0, so a stored row counts from 1 and the two never share a tag.
  private static long tagVersion(DiningSetup stored) {
    return stored.getVersion() + 1;
  }

  private static DomainException invalid(String detail) {
    return new DomainException(MenuErrorCode.DINING_SETUP_INVALID, detail);
  }

  /**
   * A location's setup as stored.
   *
   * @param plan the rooms, tables and courses
   * @param version the version that {@code If-Match} checks
   */
  public record Setup(Plan plan, long version) {}

  /**
   * How a location serves guests at tables.
   *
   * @param tablesOn whether its tills show tables
   * @param rooms the rooms with their tables, in order; a room has at least one table
   * @param courses the courses, in the order they are served
   * @param serviceCharge the service charge, or empty for none
   * @param rules how staff serve a table
   */
  public record Plan(
      boolean tablesOn,
      List<RoomPlan> rooms,
      List<CoursePlan> courses,
      Optional<ServiceChargeRule> serviceCharge,
      TableRules rules) {

    /** Copies the lists. */
    public Plan {
      rooms = List.copyOf(rooms);
      courses = List.copyOf(courses);
    }
  }

  /**
   * A room.
   *
   * @param name its name, such as "Patio"
   * @param size how large its plan is, or empty to keep the size it has
   * @param tables its tables, in order
   */
  public record RoomPlan(String name, Optional<PlanSize> size, List<TablePlan> tables) {

    /** Copies the tables. */
    public RoomPlan {
      tables = List.copyOf(tables);
    }

    private static RoomPlan of(List<DiningTable> tables) {
      Room room = tables.getFirst().getRoom();
      return new RoomPlan(
          room.name(), Optional.of(room.size()), tables.stream().map(TablePlan::of).toList());
    }
  }

  /**
   * A table.
   *
   * @param id its id, or empty for a new one
   * @param name its name or number
   * @param seats how many guests it seats
   * @param shape how it looks on a plan of the room
   * @param size how large it is there, or empty to keep the size it has
   * @param place where it stands there, or empty for a table without a place
   */
  public record TablePlan(
      Optional<UUID> id,
      String name,
      int seats,
      TableShape shape,
      Optional<PlanSize> size,
      Optional<Place> place) {

    private static TablePlan of(DiningTable table) {
      Look look = table.getLook();
      return new TablePlan(
          Optional.of(table.getId()),
          table.getName(),
          table.getSeats(),
          look.shape(),
          Optional.of(look.size()),
          look.place());
    }

    private Look look(PlanSize now) {
      return new Look(shape, size.orElse(now), place);
    }
  }

  /**
   * A course and the categories served with it.
   *
   * @param id its id, or empty for a new one
   * @param name its name
   * @param categoryIds the categories whose dishes belong to it until staff say otherwise
   */
  public record CoursePlan(Optional<UUID> id, String name, List<UUID> categoryIds) {

    /** Copies the categories. */
    public CoursePlan {
      categoryIds = List.copyOf(categoryIds);
    }
  }
}
