package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.repository.Repository;

/** Reads and saves users. */
public interface UserRepository extends Repository<User, UUID> {

  /**
   * Saves a new or changed user with their roles.
   *
   * @param user the user
   * @return the saved user
   */
  User save(User user);

  /**
   * Saves a user and writes the change to the database now, so the returned user carries the
   * version the row has after the update.
   *
   * @param user the user
   * @return the saved user
   */
  User saveAndFlush(User user);

  /**
   * Finds a user by id.
   *
   * @param id the user id
   * @return the user, or empty when there is none
   */
  Optional<User> findById(UUID id);

  /**
   * Whether the current tenant has a user with this id.
   *
   * @param id the user id
   * @return true when there is one
   */
  boolean existsById(UUID id);

  /**
   * Finds a user with a given status, such as one who may still sign in.
   *
   * @param id the user id
   * @param status the status the user must have
   * @return the user, or empty when there is none with that id and status
   */
  Optional<User> findByIdAndStatus(UUID id, UserStatus status);

  /**
   * Finds a user with their roles, for issuing a new access token outside a transaction.
   *
   * @param id the user id
   * @return the user with roles loaded, or empty when no user in this tenant has that id
   */
  @EntityGraph(attributePaths = "roles")
  Optional<User> findWithRolesById(UUID id);

  /**
   * Finds the account a sign-in names, fetching its roles in the same query.
   *
   * @param email the email, already passed through {@link User#normalizeEmail}
   * @return the user, or empty when the current tenant has no such account
   */
  @EntityGraph(attributePaths = "roles")
  Optional<User> findByEmail(String email);
}
