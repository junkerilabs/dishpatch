package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.AuditLog.Filter;
import dev.manish.dishpatch.identity.domain.AuditEntry;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The restaurant's activity log with who did what, for people to read (KAN-398). */
@Service
public class RestaurantActivity {

  private final AuditLog log;
  private final UserRepository users;

  /**
   * Creates the service.
   *
   * @param log reads the log
   * @param users names who did it
   */
  RestaurantActivity(AuditLog log, UserRepository users) {
    this.log = log;
    this.users = users;
  }

  /**
   * One page of the log, newest first.
   *
   * @param filter which entries
   * @param pageable the page; its sort is ignored
   * @return the entries and the restaurant's own person behind each
   */
  @Transactional(readOnly = true)
  public Page<Done> page(Filter filter, Pageable pageable) {
    Page<AuditEntry> entries = log.search(filter, pageable);
    List<UUID> actors =
        entries.stream().map(AuditEntry::getActorId).flatMap(Optional::stream).distinct().toList();
    Map<UUID, User> people =
        users.findByIdInAndDeletedAtIsNull(actors).stream()
            .collect(Collectors.toMap(User::getId, Function.identity()));
    return entries.map(entry -> {
      Optional<User> by = entry.getActorId().map(people::get);
      return new Done(entry, by.map(User::getName), by.flatMap(User::getStaffRole).map(Enum::name));
    });
  }

  /**
   * Something that was done.
   *
   * @param entry the entry in the log
   * @param name who did it; empty for anyone but a person of the restaurant who still has an
   *     account
   * @param staffRole their role; empty for a guest too
   */
  public record Done(AuditEntry entry, Optional<String> name, Optional<String> staffRole) {}
}
