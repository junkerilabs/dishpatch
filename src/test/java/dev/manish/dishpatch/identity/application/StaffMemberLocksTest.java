package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StaffMemberLocksTest {

  private final UserRepository users = mock(UserRepository.class);
  private final StaffMemberLocks locks = new StaffMemberLocks(users);

  @Test
  void lock_locksTheUsersRow() {
    UUID userId = UUID.randomUUID();
    when(users.lockById(userId)).thenReturn(Optional.of(userId));

    locks.lock(userId);

    verify(users).lockById(userId);
  }

  @Test
  void lock_missingUser_failsClosed() {
    UUID userId = UUID.randomUUID();
    when(users.lockById(userId)).thenReturn(Optional.empty());

    assertThatIllegalStateException().isThrownBy(() -> locks.lock(userId));
  }
}
