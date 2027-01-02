package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.ModifierRules;
import dev.manish.dishpatch.menu.SpiceLevel;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.ModifierChoice;
import dev.manish.dishpatch.menu.domain.ModifierChoiceLocation;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierChoiceLocationRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reusable modifier groups and their choices (KAN-89), such as "Spice level" with "Mild" and "Hot".
 * Limits are checked with {@link ModifierRules}, the same rules order validation uses. A group
 * belongs to one location or is shared by all; a shared group's choice can have each location's own
 * availability. Owners change any group; managers their own locations' groups and their locations'
 * availability (BR-007). Every change raises the menu revision and publishes {@link MenuChanged}.
 */
@Service
public class MenuModifiers {

  private final ModifierGroupRepository groups;
  private final ModifierChoiceLocationRepository choiceLocations;
  private final MenuItemRepository items;
  private final MenuAccess access;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param groups reads and saves modifier groups with their choices
   * @param choiceLocations reads and saves locations' availability for shared choices
   * @param items reads and saves the items that offer groups
   * @param access checks who may change what, and records each change
   * @param clock the time archives are stamped with
   */
  MenuModifiers(
      ModifierGroupRepository groups,
      ModifierChoiceLocationRepository choiceLocations,
      MenuItemRepository items,
      MenuAccess access,
      Clock clock) {
    this.groups = groups;
    this.choiceLocations = choiceLocations;
    this.items = items;
    this.access = access;
    this.clock = clock;
  }

  /**
   * The groups of one location, or the shared ones, archived ones included, by name.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location, or empty for the shared groups
   * @return the groups with their choices
   */
  @Transactional(readOnly = true)
  public List<ModifierGroup> list(StaffMember staff, Optional<UUID> locationId) {
    if (locationId.isEmpty()) {
      return groups.findByLocationIdIsNullOrderByNameAscIdAsc();
    }
    access.requireLocation(staff, locationId.get());
    return groups.findByLocationIdOrderByNameAscIdAsc(locationId.get());
  }

  /**
   * Adds a group with its first choices.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location, or {@code null} for a shared group
   * @param name the name customers read
   * @param limits how many choices a customer picks
   * @param choices the choices, in the order shown
   * @return the new group
   * @throws DomainException with {@link MenuErrorCode#MODIFIER_LIMITS_INVALID} when the limits
   *     cannot be met with these choices
   */
  @Transactional
  public ModifierGroup create(
      StaffMember staff, UUID locationId, String name, Limits limits, List<ChoiceDraft> choices) {
    access.requireEditor(staff, locationId);
    access.lock(locationId);
    MenuLimits.requireModifierGroupRoom(activeCount(locationId));
    ModifierGroup group =
        locationId == null
            ? ModifierGroup.brandWide(name)
            : ModifierGroup.forLocation(locationId, name);
    List<String> names = choices.stream().map(ChoiceDraft::name).toList();
    choices.forEach(choice -> add(group, choice, names));
    applyLimits(group, limits);
    ModifierGroup saved = groups.saveAndFlush(group);
    access.changed(locationId);
    return saved;
  }

  /**
   * Renames a group or changes its limits.
   *
   * @param staff the signed-in owner or manager
   * @param groupId the group
   * @param precondition the version the caller last read
   * @param name the new name, or empty to keep it
   * @param limits the limits to change; a part left out keeps its value
   * @return the changed group
   */
  @Transactional
  public ModifierGroup update(
      StaffMember staff,
      UUID groupId,
      IfMatch precondition,
      Optional<String> name,
      LimitChanges limits) {
    ModifierGroup group = checked(staff, groupId, precondition);
    String newName = name.orElse(group.getName());
    int newMin = limits.min().orElse(group.getMinChoices());
    Integer newMax = limits.removeMax() ? null : limits.max().orElse(max(group));
    boolean repeatable = limits.repeatable().orElse(group.isRepeatable());
    if (newName.equals(group.getName())
        && newMin == group.getMinChoices()
        && Objects.equals(newMax, max(group))
        && repeatable == group.isRepeatable()) {
      // Nothing changes, so the menu revision and every client's ETag stay as they are.
      return group;
    }
    access.lock(group.getLocationId().orElse(null));
    group.rename(newName);
    applyLimits(group, new Limits(newMin, newMax, repeatable));
    return save(group);
  }

  /**
   * Archives or restores a group. An archived group is not offered with any item.
   *
   * @param staff the signed-in owner or manager
   * @param groupId the group
   * @param precondition the version the caller last read
   * @param archived whether the group should be archived
   * @return the changed group
   */
  @Transactional
  public ModifierGroup archive(
      StaffMember staff, UUID groupId, IfMatch precondition, boolean archived) {
    ModifierGroup group = checked(staff, groupId, precondition);
    if (archived == group.isArchived()) {
      // Already as asked, so the menu revision and every client's ETag stay as they are.
      return group;
    }
    access.lock(group.getLocationId().orElse(null));
    if (archived) {
      group.archive(clock.instant());
    } else {
      MenuLimits.requireModifierGroupRoom(activeCount(group.getLocationId().orElse(null)));
      group.restore();
    }
    return save(group);
  }

  /**
   * Adds a choice at the end of a group.
   *
   * @param staff the signed-in owner or manager
   * @param groupId the group
   * @param precondition the version the caller last read
   * @param choice the new choice
   * @return the changed group
   */
  @Transactional
  public ModifierGroup addChoice(
      StaffMember staff, UUID groupId, IfMatch precondition, ChoiceDraft choice) {
    ModifierGroup group = editable(staff, groupId, precondition);
    if (group.activeChoiceCount() >= ModifierRules.CHOICES_MAX) {
      throw new DomainException(
          MenuErrorCode.MODIFIER_LIMITS_INVALID,
          "A group offers at most %d choices".formatted(ModifierRules.CHOICES_MAX));
    }
    add(
        group,
        choice,
        Stream.concat(
                Stream.of(choice.name()),
                group.getChoices().stream()
                    .filter(other -> !other.isArchived())
                    .map(ModifierChoice::getName))
            .toList());
    return save(group);
  }

  /**
   * Changes a choice's name, price, availability or chilis everywhere it shows.
   *
   * @param staff the signed-in owner or manager
   * @param groupId the group
   * @param choiceId the choice
   * @param precondition the group version the caller last read
   * @param changes the parts to change
   * @return the changed group
   */
  @Transactional
  public ModifierGroup changeChoice(
      StaffMember staff, UUID groupId, UUID choiceId, IfMatch precondition, ChoiceChanges changes) {
    ModifierGroup group = checked(staff, groupId, precondition);
    ModifierChoice choice = choice(group, choiceId);
    String newName = changes.name().orElse(choice.getName());
    BigDecimal newPrice = changes.priceDelta().orElse(choice.getPriceDelta());
    boolean newAvailable = changes.available().orElse(choice.isAvailable());
    int newSpice = changes.spiceLevel().orElse(choice.getSpiceLevel());
    if (newName.equals(choice.getName())
        && newPrice.compareTo(choice.getPriceDelta()) == 0
        && newAvailable == choice.isAvailable()
        && newSpice == choice.getSpiceLevel()) {
      return group;
    }
    access.lock(group.getLocationId().orElse(null));
    access.auditPrice(
        staff, "modifier_choice", choiceId, newName, choice.getPriceDelta(), newPrice);
    choice.change(newName, newPrice);
    choice.makeAvailable(newAvailable);
    choice.spice(newSpice);
    return save(group);
  }

  /**
   * Archives a choice, as long as the group's limits can still be met without it.
   *
   * @param staff the signed-in owner or manager
   * @param groupId the group
   * @param choiceId the choice
   * @param precondition the group version the caller last read
   * @return the changed group
   */
  @Transactional
  public ModifierGroup archiveChoice(
      StaffMember staff, UUID groupId, UUID choiceId, IfMatch precondition) {
    ModifierGroup group = checked(staff, groupId, precondition);
    ModifierChoice choice = choice(group, choiceId);
    if (choice.isArchived()) {
      return group;
    }
    access.lock(group.getLocationId().orElse(null));
    choice.archive(clock.instant());
    checkLimits(limits(group), group.activeChoiceCount());
    return save(group);
  }

  /**
   * The locations' own availability for a shared group's choices that the worker may see.
   *
   * @param staff the signed-in owner or manager
   * @param groupId the group
   * @return the rows, by choice and location
   * @throws DomainException with {@link MenuErrorCode#MODIFIER_GROUP_NOT_SHARED} for a group that
   *     belongs to one location
   */
  @Transactional(readOnly = true)
  public List<ModifierChoiceLocation> choiceLocations(StaffMember staff, UUID groupId) {
    ModifierGroup group = shared(groupId);
    List<UUID> choiceIds = group.getChoices().stream().map(ModifierChoice::getId).toList();
    return choiceLocations.findByChoiceIdInOrderByChoiceIdAscLocationIdAsc(choiceIds).stream()
        .filter(row -> staff.worksAt(row.getLocationId()))
        .toList();
  }

  /**
   * Sets a location's own availability for a choice of a shared group.
   *
   * @param staff the signed-in owner or manager of the location
   * @param groupId the shared group
   * @param choiceId the choice
   * @param locationId the location
   * @param available whether customers at the location can pick it
   * @return the location's availability
   * @throws DomainException with {@link MenuErrorCode#MODIFIER_GROUP_NOT_SHARED} for a group that
   *     belongs to one location
   */
  @Transactional
  public ModifierChoiceLocation setChoiceAvailabilityAt(
      StaffMember staff, UUID groupId, UUID choiceId, UUID locationId, boolean available) {
    requireSharedChoiceAt(staff, groupId, choiceId, locationId);
    Optional<ModifierChoiceLocation> seen =
        choiceLocations.findByChoiceIdAndLocationId(choiceId, locationId);
    if (seen.isPresent() && seen.get().isAvailable() == available) {
      return seen.get();
    }
    access.lock(locationId);
    // Read again under the lock: a request that held it first may have saved a row since.
    Optional<ModifierChoiceLocation> current =
        choiceLocations.findByChoiceIdAndLocationId(choiceId, locationId);
    ModifierChoiceLocation row =
        current.orElseGet(() -> new ModifierChoiceLocation(choiceId, locationId, available));
    row.makeAvailable(available);
    ModifierChoiceLocation saved = choiceLocations.saveAndFlush(row);
    access.changed(locationId);
    return saved;
  }

  /**
   * Removes a location's own availability for a shared choice, so the choice's own applies.
   *
   * @param staff the signed-in owner or manager of the location
   * @param groupId the shared group
   * @param choiceId the choice
   * @param locationId the location
   * @throws DomainException with {@link MenuErrorCode#MODIFIER_GROUP_NOT_SHARED} for a group that
   *     belongs to one location
   */
  @Transactional
  public void clearChoiceAvailabilityAt(
      StaffMember staff, UUID groupId, UUID choiceId, UUID locationId) {
    requireSharedChoiceAt(staff, groupId, choiceId, locationId);
    if (choiceLocations.findByChoiceIdAndLocationId(choiceId, locationId).isEmpty()) {
      return;
    }
    access.lock(locationId);
    // Read again under the lock: a request that held it first may have removed the row since.
    choiceLocations
        .findByChoiceIdAndLocationId(choiceId, locationId)
        .ifPresent(choiceLocations::delete);
    access.changed(locationId);
  }

  /**
   * Sets which groups an item offers, in the order shown, replacing the ones it had.
   *
   * @param staff the signed-in owner or manager of the item
   * @param itemId the item
   * @param precondition the item version the caller last read
   * @param groupIds the groups, once each
   * @return the changed item
   * @throws DomainException with {@link MenuErrorCode#MODIFIER_GROUP_MISMATCH} for an archived
   *     group, a group of another location, or a location's group on a shared item
   */
  @Transactional
  public MenuItem offer(StaffMember staff, UUID itemId, IfMatch precondition, List<UUID> groupIds) {
    MenuItem item = items.findById(itemId).orElseThrow(() -> MenuAccess.notFound("No such item"));
    UUID location = item.getLocationId().orElse(null);
    access.requireEditorOf(staff, location);
    precondition.check(item.getVersion());
    if (groupIds.stream().distinct().count() != groupIds.size()) {
      throw mismatch("Offer each group once");
    }
    Map<UUID, ModifierGroup> found = new HashMap<>();
    groups.findByIdIn(groupIds).forEach(group -> found.put(group.getId(), group));
    for (UUID groupId : groupIds) {
      ModifierGroup group = found.get(groupId);
      if (group == null) {
        throw MenuAccess.notFound("No such modifier group");
      }
      UUID groupLocation = group.getLocationId().orElse(null);
      if (group.isArchived() || (groupLocation != null && !groupLocation.equals(location))) {
        throw mismatch(
            "An item offers shared groups and its own location's groups that are active");
      }
    }
    if (item.getModifierGroupIds().equals(groupIds)) {
      // Already offered in this order, so the menu revision and every client's ETag stay as
      // they are. The item's version still catches a change saved meanwhile.
      return item;
    }
    access.lock(location);
    item.offerModifierGroups(groupIds);
    MenuItem saved = items.saveAndFlush(item);
    access.changed(location);
    return saved;
  }

  private static void add(ModifierGroup group, ChoiceDraft draft, List<String> names) {
    group
        .addChoice(draft.name(), draft.priceDelta())
        .spice(
            draft
                .spiceLevel()
                .orElseGet(() -> SpiceLevel.startOf(group.getName(), names, draft.name())));
  }

  private long activeCount(UUID locationId) {
    return locationId == null
        ? groups.countByLocationIdIsNullAndArchivedAtIsNull()
        : groups.countByLocationIdAndArchivedAtIsNull(locationId);
  }

  private void applyLimits(ModifierGroup group, Limits limits) {
    checkLimits(limits, group.activeChoiceCount());
    group.allowRepeats(limits.repeatable());
    if (limits.max() == null) {
      group.limitChoices(limits.min());
    } else {
      group.limitChoices(limits.min(), limits.max());
    }
  }

  private static Limits limits(ModifierGroup group) {
    return new Limits(group.getMinChoices(), max(group), group.isRepeatable());
  }

  private static void checkLimits(Limits limits, int offered) {
    if (!ModifierRules.canBeMet(limits.min(), limits.max(), offered, limits.repeatable())) {
      throw new DomainException(
          MenuErrorCode.MODIFIER_LIMITS_INVALID,
          "The minimum must not be above the maximum, and neither above the %d choices offered"
              .formatted(offered));
    }
  }

  private static Integer max(ModifierGroup group) {
    return group.getMaxChoices().isPresent() ? group.getMaxChoices().getAsInt() : null;
  }

  /**
   * Checks the choice belongs to a shared group and the worker may change the location. The caller
   * locks the location's menu only when it changes something, since the lock raises its revision.
   */
  private void requireSharedChoiceAt(
      StaffMember staff, UUID groupId, UUID choiceId, UUID locationId) {
    choice(shared(groupId), choiceId);
    access.requireLocation(staff, locationId);
  }

  /**
   * A group shared by every location. A location's own group gets the same answer whoever asks, so
   * the answer never tells a worker which location a group belongs to.
   */
  private ModifierGroup shared(UUID groupId) {
    ModifierGroup group = group(groupId);
    if (group.getLocationId().isPresent()) {
      throw new DomainException(
          MenuErrorCode.MODIFIER_GROUP_NOT_SHARED, "Change a location's own group directly");
    }
    return group;
  }

  private ModifierGroup editable(StaffMember staff, UUID groupId, IfMatch precondition) {
    ModifierGroup group = group(groupId);
    access.requireEditorOf(staff, group.getLocationId().orElse(null));
    access.lock(group.getLocationId().orElse(null));
    precondition.check(group.getVersion());
    return group;
  }

  /**
   * The group the worker may change, at the version they last read, without locking the menu: for
   * changes that may turn out to change nothing. The caller locks before it changes anything; the
   * group's own version still catches a change saved meanwhile.
   */
  private ModifierGroup checked(StaffMember staff, UUID groupId, IfMatch precondition) {
    ModifierGroup group = group(groupId);
    access.requireEditorOf(staff, group.getLocationId().orElse(null));
    precondition.check(group.getVersion());
    return group;
  }

  private ModifierGroup save(ModifierGroup group) {
    ModifierGroup saved = groups.saveAndFlush(group);
    access.changed(group.getLocationId().orElse(null));
    return saved;
  }

  private ModifierGroup group(UUID groupId) {
    return groups.findById(groupId).orElseThrow(() -> MenuAccess.notFound("No such group"));
  }

  private static ModifierChoice choice(ModifierGroup group, UUID choiceId) {
    return group.choice(choiceId).orElseThrow(() -> MenuAccess.notFound("No such choice"));
  }

  private static DomainException mismatch(String detail) {
    return new DomainException(MenuErrorCode.MODIFIER_GROUP_MISMATCH, detail);
  }

  /**
   * How many choices a customer picks.
   *
   * @param min the fewest
   * @param max the most, or {@code null} for no limit
   * @param repeatable whether a choice may be picked more than once, each time counted
   */
  public record Limits(int min, Integer max, boolean repeatable) {

    /**
     * Limits on a group whose choices are picked once.
     *
     * @param min the fewest
     * @param max the most, or {@code null} for no limit
     */
    public Limits(int min, Integer max) {
      this(min, max, false);
    }
  }

  /**
   * Changes to a group's limits.
   *
   * @param min the new minimum, or empty to keep it
   * @param max the new maximum, or empty to keep it
   * @param removeMax whether to remove the maximum, so a customer may pick any number
   * @param repeatable whether a choice may be picked more than once, or empty to keep that
   */
  public record LimitChanges(
      Optional<Integer> min,
      Optional<Integer> max,
      boolean removeMax,
      Optional<Boolean> repeatable) {

    boolean changesAnything() {
      return min.isPresent() || max.isPresent() || removeMax || repeatable.isPresent();
    }
  }

  /**
   * A new choice.
   *
   * @param name the name customers read
   * @param priceDelta what it adds to the item's price, zero or more
   * @param spiceLevel its chilis, 0 to 3, or empty for what its name usually stands for
   */
  public record ChoiceDraft(String name, BigDecimal priceDelta, Optional<Integer> spiceLevel) {

    /**
     * A choice that starts with the chilis that its name usually stands for.
     *
     * @param name the name customers read
     * @param priceDelta what it adds to the item's price, zero or more
     */
    public ChoiceDraft(String name, BigDecimal priceDelta) {
      this(name, priceDelta, Optional.empty());
    }

    /** Treats a missing price as free. */
    public ChoiceDraft {
      Objects.requireNonNull(name, "name");
      priceDelta = Objects.requireNonNullElse(priceDelta, BigDecimal.ZERO);
    }
  }

  /**
   * The parts of a choice to change; an empty part keeps its value.
   *
   * @param name the new name
   * @param priceDelta the new price
   * @param available whether customers can pick it
   * @param spiceLevel the new chilis, 0 to 3
   */
  public record ChoiceChanges(
      Optional<String> name,
      Optional<BigDecimal> priceDelta,
      Optional<Boolean> available,
      Optional<Integer> spiceLevel) {}
}
