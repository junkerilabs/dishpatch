package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.menu.domain.ModifierChoice;
import dev.manish.dishpatch.menu.domain.ModifierChoiceLocation;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierChoiceLocationRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * A location's own availability is read again once the menu is locked, so two requests for the same
 * choice and location one after another never both insert, or delete a row already gone.
 */
class MenuModifiersTest {

  private final ModifierGroupRepository groups = mock(ModifierGroupRepository.class);
  private final ModifierChoiceLocationRepository choiceLocations =
      mock(ModifierChoiceLocationRepository.class);
  private final MenuAccess access = mock(MenuAccess.class);
  private final MenuModifiers modifiers =
      new MenuModifiers(
          groups, choiceLocations, mock(MenuItemRepository.class), access, Clock.systemUTC());
  private final StaffMember owner = StaffMember.owner(UUID.randomUUID());
  private final UUID groupId = UUID.randomUUID();
  private final UUID choiceId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();

  @BeforeEach
  void sharedGroupWithTheChoice() {
    ModifierGroup group = mock(ModifierGroup.class);
    when(group.getLocationId()).thenReturn(Optional.empty());
    when(group.choice(choiceId)).thenReturn(Optional.of(mock(ModifierChoice.class)));
    when(groups.findById(groupId)).thenReturn(Optional.of(group));
    when(choiceLocations.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
  }

  @Test
  void settingAvailability_updatesTheRowSavedWhileItWaitedForTheLock() {
    ModifierChoiceLocation savedMeanwhile = new ModifierChoiceLocation(choiceId, locationId, true);
    when(choiceLocations.findByChoiceIdAndLocationId(choiceId, locationId))
        .thenReturn(Optional.empty(), Optional.of(savedMeanwhile));

    ModifierChoiceLocation saved =
        modifiers.setChoiceAvailabilityAt(owner, groupId, choiceId, locationId, false);

    assertThat(saved).isSameAs(savedMeanwhile);
    assertThat(saved.isAvailable()).isFalse();
    InOrder order = inOrder(access, choiceLocations);
    order.verify(access).lock(locationId);
    order.verify(choiceLocations).findByChoiceIdAndLocationId(choiceId, locationId);
    order.verify(choiceLocations).saveAndFlush(savedMeanwhile);
  }

  @Test
  void clearingAvailability_deletesNothing_whenTheRowWentWhileItWaitedForTheLock() {
    when(choiceLocations.findByChoiceIdAndLocationId(choiceId, locationId))
        .thenReturn(
            Optional.of(new ModifierChoiceLocation(choiceId, locationId, false)), Optional.empty());

    modifiers.clearChoiceAvailabilityAt(owner, groupId, choiceId, locationId);

    verify(access).lock(locationId);
    verify(choiceLocations, never()).delete(any());
  }

  @Test
  void clearingAvailability_thatIsNotSet_leavesTheMenuAlone() {
    when(choiceLocations.findByChoiceIdAndLocationId(choiceId, locationId))
        .thenReturn(Optional.empty());

    modifiers.clearChoiceAvailabilityAt(owner, groupId, choiceId, locationId);

    verify(access, never()).lock(any());
    verify(access, never()).changed(any());
  }
}
