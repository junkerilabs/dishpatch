package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OwnerContactLookupTest {

  private final UUID userId = UUID.randomUUID();
  private final UserRepository users = mock(UserRepository.class);
  private final OwnerContactLookup lookup = new OwnerContactLookup(users);

  @Test
  void activeOwnerIds_comeFromTheUserTable() {
    List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID());
    when(users.findActiveOwnerIds()).thenReturn(ids);

    assertThat(lookup.activeOwnerIds()).isEqualTo(ids);
  }

  @Test
  void anActiveOwner_isReachedAtTheirSignInEmail() {
    User owner = user(Role.OWNER);
    when(users.findWithRolesById(userId)).thenReturn(Optional.of(owner));

    assertThat(lookup.activeOwner(userId))
        .contains(new OwnerContact(owner.getEmail(), owner.getName()));
  }

  @Test
  void disabledOwners_managers_andMissingUsers_areNotReached() {
    User disabled = user(Role.OWNER);
    disabled.disable();
    when(users.findWithRolesById(userId)).thenReturn(Optional.of(disabled));
    assertThat(lookup.activeOwner(userId)).isEmpty();

    when(users.findWithRolesById(userId)).thenReturn(Optional.of(user(Role.MANAGER)));
    assertThat(lookup.activeOwner(userId)).isEmpty();

    when(users.findWithRolesById(userId)).thenReturn(Optional.empty());
    assertThat(lookup.activeOwner(userId)).isEmpty();
  }

  @Test
  void theContact_keepsPersonalDataOutOfItsText() {
    assertThat(new OwnerContact(TestData.email(), TestData.fullName()))
        .hasToString("OwnerContact[]");
  }

  private static User user(Role role) {
    return new User(TestData.email(), "{noop}hash", TestData.fullName(), role);
  }
}
