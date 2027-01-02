package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.StaffDirectory;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads who works at a location from the accounts. */
@Service
class StaffDirectoryLookup implements StaffDirectory {

  private final UserRepository users;

  StaffDirectoryLookup(UserRepository users) {
    this.users = users;
  }

  @Override
  @Transactional(readOnly = true)
  public List<StaffPerson> at(UUID locationId) {
    return users.findStaffAt(locationId).stream()
        .map(user -> new StaffPerson(user.getId(), user.getName()))
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<StaffPerson> find(UUID locationId, UUID userId) {
    return at(locationId).stream().filter(person -> person.id().equals(userId)).findFirst();
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, String> numbers(Collection<UUID> userIds) {
    return users.findByIdInAndDeletedAtIsNull(userIds).stream()
        .filter(user -> user.getEmployeeNumber().isPresent())
        .collect(Collectors.toMap(User::getId, user -> user.getEmployeeNumber().orElseThrow()));
  }
}
