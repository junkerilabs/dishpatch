package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads a user's contact details for other modules (KAN-105). */
@Service
class CustomerContactLookup implements CustomerContacts {

  private final UserRepository users;

  /**
   * Creates the lookup.
   *
   * @param users the user table
   */
  CustomerContactLookup(UserRepository users) {
    this.users = users;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Contact> find(UUID userId) {
    return users
        .findByIdAndStatus(userId, UserStatus.ACTIVE)
        .map(user -> new Contact(user.getEmail(), user.getName()));
  }
}
