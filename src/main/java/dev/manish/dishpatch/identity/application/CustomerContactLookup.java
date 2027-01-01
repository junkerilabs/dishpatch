package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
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
        .flatMap(user -> user.findEmail().map(email -> new Contact(email, user.getName())));
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<UUID> accountOf(String email) {
    return users
        .findByEmail(email.strip().toLowerCase(Locale.ROOT))
        .filter(user -> user.getStatus() == UserStatus.ACTIVE)
        .map(User::getId);
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, Person> people(Collection<UUID> userIds) {
    if (userIds.isEmpty()) {
      return Map.of();
    }
    return users.findByIdInAndDeletedAtIsNull(userIds).stream()
        .collect(
            Collectors.toMap(
                User::getId,
                user -> new Person(user.getName(), user.findEmail(), user.getPhone())));
  }
}
