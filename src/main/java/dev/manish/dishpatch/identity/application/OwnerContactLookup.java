package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads the bound tenant's active owners from the user table. */
@Service
@Transactional(readOnly = true)
public class OwnerContactLookup implements OwnerContacts {

  private final UserRepository users;

  /**
   * Creates the lookup.
   *
   * @param users the user table
   */
  public OwnerContactLookup(UserRepository users) {
    this.users = users;
  }

  @Override
  public List<UUID> activeOwnerIds() {
    return users.findActiveOwnerIds();
  }

  @Override
  public Optional<OwnerContact> activeOwner(UUID userId) {
    return users
        .findWithRolesById(userId)
        .filter(user -> user.getStatus() == UserStatus.ACTIVE)
        .filter(user -> user.getRoles().contains(Role.OWNER))
        .map(user -> new OwnerContact(user.getEmail(), user.getName()));
  }
}
