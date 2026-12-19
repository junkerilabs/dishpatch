package dev.manish.dishpatch.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StaffMemberTest {

  private static final UUID USER = UUID.randomUUID();
  private static final UUID MAIN_STREET = UUID.randomUUID();
  private static final UUID HARBOR = UUID.randomUUID();

  @Test
  void owner_worksEverywhere() {
    assertThat(StaffMember.owner(USER).worksAt(HARBOR)).isTrue();
  }

  @Test
  void managerOrStaff_worksOnlyAtTheirLocations() {
    Set<UUID> locations = new HashSet<>(Set.of(MAIN_STREET));
    StaffMember manager = StaffMember.at(USER, locations);
    locations.add(HARBOR);

    assertThat(manager.worksAt(MAIN_STREET)).isTrue();
    assertThat(manager.worksAt(HARBOR)).isFalse();
  }

  @Test
  void missingParts_areRefused() {
    assertThatNullPointerException().isThrownBy(() -> StaffMember.at(null, Set.of()));
    assertThatNullPointerException().isThrownBy(() -> StaffMember.at(USER, null));
  }
}
