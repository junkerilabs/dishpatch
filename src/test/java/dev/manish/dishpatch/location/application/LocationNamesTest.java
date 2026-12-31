package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.location.infrastructure.LocationNameRows;
import dev.manish.dishpatch.location.infrastructure.LocationNameRows.Row;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Which location a person means by a name (KAN-397). */
class LocationNamesTest {

  private static final Row CLOSED = row("old-town", "Old Town", true);
  private static final Row MAIN = row("main", "Main", false);
  private static final Row MAIN_STREET = row("main-street", "Main Street", false);
  private static final Row MALL_EAST = row("mall-east", "Mall", false);
  private static final Row MALL_WEST = row("mall-west", "Mall", false);
  private static final StaffMember OWNER = StaffMember.owner(UUID.randomUUID());

  private final LocationNameRows rows = mock();
  private final LocationNames names = new LocationNames(rows);

  @BeforeEach
  void fiveLocations() {
    given(rows.all()).willReturn(List.of(CLOSED, MAIN, MAIN_STREET, MALL_EAST, MALL_WEST));
  }

  @ParameterizedTest
  @CsvSource({
    "Main, Main",
    "' main ', Main",
    "street, Main Street",
    "main-street, Main Street",
    "mall-west, Mall (mall-west)",
    "mall (mall-east), Mall (mall-east)"
  })
  void name_findsTheOneLocationMeant(String asked, String expected) {
    assertThat(names.choose(OWNER, asked))
        .singleElement()
        .extracting(NamedLocation::name)
        .isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"Mall", "Ma", "Atlantis", "Old Town"})
  void name_thatFitsNoneOrSeveral_isRefusedWithTheChoices(String asked) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> names.choose(OWNER, asked))
        .extracting(refused -> refused.getBody().getDetail())
        .asString()
        .endsWith("Main; Main Street; Mall (mall-east); Mall (mall-west)");
  }

  @Test
  void archivedLocation_isFoundOnlyForHistory_andComesLast() {
    assertThat(names.chooseWithArchived(OWNER, "old town")).hasSize(1);
    assertThat(names.chooseWithArchived(OWNER, null)).last().returns(true, NamedLocation::archived);
    assertThat(names.all(OWNER)).hasSize(4);
  }

  @Test
  void manager_choosesAmongTheirOwn_andLearnsNoOther() {
    StaffMember manager = StaffMember.managerAt(UUID.randomUUID(), Set.of(MALL_EAST.id()));

    assertThat(names.choose(manager, " ")).extracting(NamedLocation::name).containsExactly("Mall");
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> names.choose(manager, "Main"))
        .extracting(refused -> refused.getBody().getDetail())
        .asString()
        .doesNotContain("Main", "(");
    StaffMember nowhere = StaffMember.managerAt(UUID.randomUUID(), Set.of());
    assertThat(names.all(nowhere)).isEmpty();
    assertThatExceptionOfType(DomainException.class).isThrownBy(() -> names.choose(nowhere, null));
  }

  private static Row row(String slug, String name, boolean archived) {
    return new Row(
        UUID.randomUUID(),
        slug,
        name,
        "Springfield",
        ZoneId.of("America/Chicago"),
        Currency.getInstance("USD"),
        archived);
  }
}
