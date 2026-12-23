package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.security.StaffMemberLock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Locks staff rows for other modules through {@link StaffMemberLock} (KAN-254). */
@Service
public class StaffMemberLocks implements StaffMemberLock {

  private final UserRepository users;

  /**
   * Creates the locks.
   *
   * @param users locks user rows
   */
  StaffMemberLocks(UserRepository users) {
    this.users = users;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void lock(UUID userId) {
    if (users.lockById(userId).isEmpty()) {
      throw new IllegalStateException("The staff member's row was not found to lock");
    }
  }
}
