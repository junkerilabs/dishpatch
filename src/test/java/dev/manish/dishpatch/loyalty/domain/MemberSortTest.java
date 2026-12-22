package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** The member list's sorts, and how a member's sort value goes into a cursor and back. */
class MemberSortTest {

  private static final Instant JOINED = Instant.parse("2026-11-02T09:15:30.123456Z");
  private static final Instant ACTIVE = Instant.parse("2026-12-20T18:00:00Z");

  @ParameterizedTest(name = "{0} is {1}")
  @CsvSource({
    "balance, BALANCE",
    "lifetimePoints, LIFETIME_POINTS",
    "lastActivityAt, LAST_ACTIVITY",
    "name, NAME",
    "joinedAt, JOINED"
  })
  void byProperty_findsEachSort(String property, MemberSort sort) {
    assertThat(MemberSort.byProperty(property)).contains(sort);
    assertThat(sort.property()).isEqualTo(property);
  }

  @Test
  void byProperty_refusesOtherNames() {
    assertThat(MemberSort.byProperty("email")).isEmpty();
    assertThat(MemberSort.byProperty("BALANCE")).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(MemberSort.class)
  void formatThenParse_givesBackTheSortValue(MemberSort sort) {
    Object value = listing(ACTIVE).sortValue(sort);

    assertThat(sort.parse(sort.format(value))).isEqualTo(value);
  }

  @Test
  void sortValue_isEachColumn_andTheEpochForNoActivity() {
    MemberListing member = listing(null);

    assertThat(member.sortValue(MemberSort.BALANCE)).isEqualTo(120);
    assertThat(member.sortValue(MemberSort.LIFETIME_POINTS)).isEqualTo(900);
    assertThat(member.sortValue(MemberSort.LAST_ACTIVITY)).isEqualTo(Instant.EPOCH);
    assertThat(member.sortValue(MemberSort.NAME)).isEqualTo("ana~smith");
    assertThat(member.sortValue(MemberSort.JOINED)).isEqualTo(JOINED);
    assertThat(listing(ACTIVE).sortValue(MemberSort.LAST_ACTIVITY)).isEqualTo(ACTIVE);
  }

  @Test
  void parse_refusesValuesOfAnotherSort() {
    assertThatThrownBy(() -> MemberSort.BALANCE.parse("not-a-number"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> MemberSort.JOINED.parse("120"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static MemberListing listing(Instant lastActivity) {
    return new MemberListing(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "Ana~Smith",
        "ana@example.com",
        true,
        JOINED,
        120,
        0,
        900,
        lastActivity,
        null,
        null,
        null,
        false,
        "ana~smith");
  }
}
