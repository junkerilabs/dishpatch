package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.application.MenuItems.ItemDraft;
import dev.manish.dishpatch.menu.application.MenuModifiers.ChoiceChanges;
import dev.manish.dishpatch.menu.application.MenuModifiers.ChoiceDraft;
import dev.manish.dishpatch.menu.application.MenuModifiers.LimitChanges;
import dev.manish.dishpatch.menu.application.MenuModifiers.Limits;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.ModifierChoice;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions.Revisions;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Modifier groups, choices and the groups items offer, against the real schema (KAN-89): limits
 * that customers can always meet, location availability for shared choices, and who may change what
 * (BR-007).
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class MenuModifiersIT {

  private static final List<ChoiceDraft> SPICE =
      List.of(
          new ChoiceDraft("Mild", null),
          new ChoiceDraft("Hot", new BigDecimal("0.5")),
          new ChoiceDraft("Very hot", BigDecimal.ONE));

  @Autowired private MenuModifiers modifiers;
  @Autowired private MenuItems items;
  @Autowired private MenuCategories categories;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private MenuRevisions revisions;
  @Autowired private DataSource dataSource;

  private TwoTenants tenants;
  private StaffMember owner;
  private UUID main;

  @BeforeEach
  void setUp() {
    tenants = TwoTenants.create(tenantRepository, "menu-modifiers-%s".formatted(UUID.randomUUID()));
    owner = StaffMember.owner(UUID.randomUUID());
    main = saveLocation("main");
  }

  @Test
  void create_savesTheGroupWithItsChoicesAndLimits() {
    ModifierGroup group = shared(new Limits(1, 1));

    assertThat(group.getChoices())
        .extracting(ModifierChoice::getName, c -> c.getSortOrder().orElseThrow())
        .containsExactly(tuple("Mild", 0), tuple("Hot", 1), tuple("Very hot", 2));
    assertThat(group.getChoices().get(0).getPriceDelta()).isEqualByComparingTo("0.00");
    assertThat(group.getMinChoices()).isEqualTo(1);
    assertThat(group.getMaxChoices()).hasValue(1);
    assertThat(as(() -> modifiers.list(owner, Optional.empty()))).hasSize(1);
  }

  @Test
  void limitsThatCannotBeMet_areRefused_atCreateUpdateAndChoiceArchive() {
    assertCode(
        () -> modifiers.create(owner, null, "Spice", new Limits(4, null), SPICE),
        MenuErrorCode.MODIFIER_LIMITS_INVALID);
    ModifierGroup group = shared(new Limits(3, null));

    assertCode(
        () ->
            modifiers.update(
                owner,
                group.getId(),
                ifMatch(group.getVersion()),
                Optional.empty(),
                new LimitChanges(Optional.empty(), Optional.of(1), false, Optional.empty())),
        MenuErrorCode.MODIFIER_LIMITS_INVALID);
    UUID mild = group.getChoices().get(0).getId();
    assertCode(
        () -> modifiers.archiveChoice(owner, group.getId(), mild, ifMatch(group.getVersion())),
        MenuErrorCode.MODIFIER_LIMITS_INVALID);
  }

  @Test
  void update_keepsTheLimitsLeftOut_andCanRemoveTheMaximum() {
    ModifierGroup group = shared(new Limits(1, 2));

    ModifierGroup renamed =
        as(() ->
            modifiers.update(
                owner,
                group.getId(),
                ifMatch(group.getVersion()),
                Optional.of("Heat"),
                new LimitChanges(Optional.of(2), Optional.empty(), false, Optional.empty())));
    ModifierGroup unlimited =
        as(() ->
            modifiers.update(
                owner,
                group.getId(),
                ifMatch(renamed.getVersion()),
                Optional.empty(),
                new LimitChanges(Optional.empty(), Optional.empty(), true, Optional.empty())));

    assertThat(renamed.getName()).isEqualTo("Heat");
    assertThat(renamed.getMinChoices()).isEqualTo(2);
    assertThat(renamed.getMaxChoices()).hasValue(2);
    assertThat(unlimited.getMaxChoices()).isEmpty();
    assertThat(unlimited.getMinChoices()).isEqualTo(2);
  }

  @Test
  void choices_canBeAddedChangedAndArchived() {
    ModifierGroup group = shared(new Limits(0, null));
    UUID hot = group.getChoices().get(1).getId();

    ModifierGroup added =
        as(() ->
            modifiers.addChoice(
                owner,
                group.getId(),
                ifMatch(group.getVersion()),
                new ChoiceDraft("Extra hot", new BigDecimal("1.25"))));
    ModifierGroup changed =
        as(() ->
            modifiers.changeChoice(
                owner,
                group.getId(),
                hot,
                ifMatch(added.getVersion()),
                new ChoiceChanges(
                    Optional.of("Spicy"), Optional.empty(), Optional.of(false), Optional.empty())));
    ModifierGroup archived =
        as(() -> modifiers.archiveChoice(owner, group.getId(), hot, ifMatch(changed.getVersion())));

    assertThat(added.activeChoiceCount()).isEqualTo(4);
    ModifierChoice spicy = changed.choice(hot).orElseThrow();
    assertThat(spicy.getName()).isEqualTo("Spicy");
    assertThat(spicy.isAvailable()).isFalse();
    assertThat(archived.activeChoiceCount()).isEqualTo(3);
  }

  @Test
  void choicePriceChange_isAudited() {
    ModifierGroup group = shared(new Limits(0, null));
    ModifierChoice hot = group.getChoices().get(1);
    as(() ->
        modifiers.changeChoice(
            owner,
            group.getId(),
            hot.getId(),
            ifMatch(group.getVersion()),
            new ChoiceChanges(
                Optional.of("Extra hot"),
                Optional.of(new BigDecimal("2.75")),
                Optional.empty(),
                Optional.empty())));

    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select detail from audit_events
                    where action = 'MENU_PRICE_CHANGED' and target_type = 'modifier_choice'
                      and target_id = ?
                    """)
                .param(hot.getId().toString())
                .query(String.class)
                .single())
        .startsWith("Extra hot. Price: ")
        .endsWith(" to 2.75");
  }

  @Test
  void archiveAndRestore_flipTheGroup() {
    ModifierGroup group = shared(new Limits(0, null));

    ModifierGroup archived =
        as(() -> modifiers.archive(owner, group.getId(), ifMatch(group.getVersion()), true));
    ModifierGroup restored =
        as(() -> modifiers.archive(owner, group.getId(), ifMatch(archived.getVersion()), false));

    assertThat(archived.isArchived()).isTrue();
    assertThat(restored.isArchived()).isFalse();
  }

  @Test
  void sharedChoice_hasEachLocationsOwnAvailability() {
    ModifierGroup group = shared(new Limits(0, null));
    UUID hot = group.getChoices().get(1).getId();

    as(() -> modifiers.setChoiceAvailabilityAt(owner, group.getId(), hot, main, false));
    as(() -> modifiers.setChoiceAvailabilityAt(owner, group.getId(), hot, main, true));

    assertThat(as(() -> modifiers.choiceLocations(owner, group.getId())))
        .singleElement()
        .satisfies(row -> assertThat(row.isAvailable()).isTrue());
    as(() -> {
      modifiers.clearChoiceAvailabilityAt(owner, group.getId(), hot, main);
      return null;
    });
    assertThat(as(() -> modifiers.choiceLocations(owner, group.getId()))).isEmpty();

    ModifierGroup local =
        as(() -> modifiers.create(owner, main, "Sauce", new Limits(0, null), SPICE));
    UUID localChoice = local.getChoices().get(0).getId();
    assertCode(
        () -> modifiers.setChoiceAvailabilityAt(owner, local.getId(), localChoice, main, false),
        MenuErrorCode.MODIFIER_GROUP_NOT_SHARED);
  }

  @Test
  void clearingAvailability_checksTheGroupAndTheLocation_likeSettingIt() {
    UUID airport = saveLocation("airport");
    StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(main));
    ModifierGroup spice = shared(new Limits(0, null));
    UUID hot = spice.getChoices().get(1).getId();
    ModifierGroup local =
        as(() -> modifiers.create(owner, main, "Sauce", new Limits(0, null), SPICE));
    UUID localChoice = local.getChoices().get(0).getId();

    assertCode(
        () -> modifiers.clearChoiceAvailabilityAt(owner, local.getId(), localChoice, main),
        MenuErrorCode.MODIFIER_GROUP_NOT_SHARED);
    assertCode(
        () -> modifiers.clearChoiceAvailabilityAt(manager, spice.getId(), hot, airport),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
    assertThatThrownBy(() ->
            as(() -> {
              modifiers.clearChoiceAvailabilityAt(owner, spice.getId(), hot, UUID.randomUUID());
              return null;
            }))
        .isInstanceOf(DomainException.class);
  }

  @Test
  void changesThatChangeNothing_keepTheVersionAndTheMenuRevision() {
    ModifierGroup group = shared(new Limits(1, 2));
    UUID hot = group.getChoices().get(1).getId();
    as(() -> modifiers.setChoiceAvailabilityAt(owner, group.getId(), hot, main, false));
    final Revisions before = as(() -> revisions.current(main));

    ModifierGroup same =
        as(() ->
            modifiers.update(
                owner,
                group.getId(),
                ifMatch(group.getVersion()),
                Optional.of(group.getName()),
                new LimitChanges(Optional.of(1), Optional.of(2), false, Optional.empty())));
    ModifierGroup sameChoice =
        as(() ->
            modifiers.changeChoice(
                owner,
                group.getId(),
                hot,
                ifMatch(same.getVersion()),
                new ChoiceChanges(
                    Optional.of("Hot"),
                    Optional.of(new BigDecimal("0.50")),
                    Optional.of(true),
                    Optional.empty())));
    as(() -> modifiers.setChoiceAvailabilityAt(owner, group.getId(), hot, main, false));

    assertThat(same.getVersion()).isEqualTo(group.getVersion());
    assertThat(sameChoice.getVersion()).isEqualTo(group.getVersion());
    assertThat(as(() -> revisions.current(main))).isEqualTo(before);
  }

  @Test
  void archivingWhatIsAlreadySo_keepsTheVersionAndTheMenuRevision() {
    ModifierGroup group = shared(new Limits(0, null));
    UUID hot = group.getChoices().get(1).getId();
    ModifierGroup changed =
        as(() -> modifiers.archiveChoice(owner, group.getId(), hot, ifMatch(group.getVersion())));
    final Revisions before = as(() -> revisions.current(main));

    ModifierGroup stillActive =
        as(() -> modifiers.archive(owner, group.getId(), ifMatch(changed.getVersion()), false));
    ModifierGroup choiceStillArchived =
        as(() -> modifiers.archiveChoice(owner, group.getId(), hot, ifMatch(changed.getVersion())));

    assertThat(stillActive.getVersion()).isEqualTo(changed.getVersion());
    assertThat(choiceStillArchived.getVersion()).isEqualTo(changed.getVersion());
    assertThat(as(() -> revisions.current(main))).isEqualTo(before);
  }

  @Test
  void choiceLocations_refuseOneLocationsGroup_withoutSayingWhoseItIs() {
    UUID airport = saveLocation("airport");
    StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(main));
    ModifierGroup local =
        as(() -> modifiers.create(owner, airport, "Sauce", new Limits(0, null), SPICE));

    assertCode(
        () -> modifiers.choiceLocations(owner, local.getId()),
        MenuErrorCode.MODIFIER_GROUP_NOT_SHARED);
    assertCode(
        () -> modifiers.choiceLocations(manager, local.getId()),
        MenuErrorCode.MODIFIER_GROUP_NOT_SHARED);
  }

  @Test
  void offer_setsTheItemsGroups_andRefusesGroupsItCannotHave() {
    UUID category = as(() -> categories.create(owner, null, "Mains", "")).getId();
    MenuItem item =
        as(() ->
            items.create(
                owner,
                new ItemDraft(
                    category, null, "Dal", "", BigDecimal.TEN, List.of(), null, KitchenMark.NONE)));
    ModifierGroup spice = shared(new Limits(0, null));
    ModifierGroup local =
        as(() -> modifiers.create(owner, main, "Sauce", new Limits(0, null), SPICE));
    final ModifierGroup archived = shared(new Limits(0, null));
    as(() -> modifiers.archive(owner, archived.getId(), ifMatch(archived.getVersion()), true));

    MenuItem offering =
        as(() ->
            modifiers.offer(
                owner, item.getId(), ifMatch(item.getVersion()), List.of(spice.getId())));

    assertThat(offering.getModifierGroupIds()).containsExactly(spice.getId());
    for (List<UUID> wrong :
        List.of(
            List.of(local.getId()),
            List.of(archived.getId()),
            List.of(spice.getId(), spice.getId()))) {
      assertCode(
          () -> modifiers.offer(owner, item.getId(), ifMatch(offering.getVersion()), wrong),
          MenuErrorCode.MODIFIER_GROUP_MISMATCH);
    }
    assertCode(
        () ->
            modifiers.offer(
                owner, item.getId(), ifMatch(offering.getVersion()), List.of(UUID.randomUUID())),
        PlatformErrorCode.NOT_FOUND);

    final Revisions before = as(() -> revisions.current(main));
    MenuItem same =
        as(() ->
            modifiers.offer(
                owner, item.getId(), ifMatch(offering.getVersion()), List.of(spice.getId())));
    assertThat(same.getVersion()).isEqualTo(offering.getVersion());
    assertThat(as(() -> revisions.current(main))).isEqualTo(before);
  }

  @Test
  void manager_changesOwnGroupsAndOwnLocationAvailability_only() {
    UUID airport = saveLocation("airport");
    StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(main));
    ModifierGroup spice = shared(new Limits(0, null));
    UUID hot = spice.getChoices().get(1).getId();

    ModifierGroup own =
        as(() -> modifiers.create(manager, main, "Sauce", new Limits(0, null), SPICE));
    as(() -> modifiers.setChoiceAvailabilityAt(manager, spice.getId(), hot, main, false));
    as(() -> modifiers.setChoiceAvailabilityAt(owner, spice.getId(), hot, airport, false));

    assertThat(own.getLocationId()).contains(main);
    assertThat(as(() -> modifiers.choiceLocations(manager, spice.getId())))
        .singleElement()
        .satisfies(row -> assertThat(row.getLocationId()).isEqualTo(main));
    assertCode(
        () -> modifiers.create(manager, null, "Mine", new Limits(0, null), List.of()),
        LocationScopeErrorCode.OWNERS_ONLY);
    assertCode(
        () -> modifiers.archive(manager, spice.getId(), ifMatch(spice.getVersion()), true),
        LocationScopeErrorCode.OWNERS_ONLY);
    assertCode(
        () -> modifiers.setChoiceAvailabilityAt(manager, spice.getId(), hot, airport, true),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
    assertCode(
        () -> modifiers.list(manager, Optional.of(airport)),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
  }

  @Test
  void create_atTheCap_isRefused_untilOneIsArchived() {
    UUID tenantId = tenants.owner().getId();
    // Fill the brand-wide part to one below the cap without going through the service each time.
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into menu_modifier_groups (id, tenant_id, location_id, name)
            select gen_random_uuid(), ?, null, 'Group ' || g
            from generate_series(1, ?) g
            """)
        .params(tenantId, MenuLimits.MAX_MODIFIER_GROUPS - 1)
        .update();

    ModifierGroup last = shared(new Limits(0, null));
    assertCode(
        () -> modifiers.create(owner, null, "One too many", new Limits(0, null), SPICE),
        MenuErrorCode.MENU_LIMIT_REACHED);
    as(() -> modifiers.archive(owner, last.getId(), ifMatch(last.getVersion()), true));
    assertThat(shared(new Limits(0, null)).getName()).startsWith("Spice");
  }

  private ModifierGroup shared(Limits limits) {
    return as(() ->
        modifiers.create(owner, null, "Spice %s".formatted(UUID.randomUUID()), limits, SPICE));
  }

  private void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(() ->
            as(() -> {
              call.run();
              return null;
            }))
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private static IfMatch ifMatch(long version) {
    return IfMatch.require(IfMatch.etag(version).formattedTag());
  }

  private UUID saveLocation(String slug) {
    return as(() ->
        locations
            .save(
                new Location(
                    slug,
                    "Main Street",
                    new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                    "+12125550123",
                    ZoneId.of("America/New_York"),
                    Currency.getInstance("USD"),
                    "MS-"))
            .getId());
  }

  private <T> T as(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), work);
  }
}
