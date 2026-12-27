package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.UserAuthenticator;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Staff members' authenticator apps (KAN-182). */
public interface UserAuthenticatorRepository extends Repository<UserAuthenticator, UUID> {

  /**
   * Saves an authenticator.
   *
   * @param authenticator the authenticator
   * @return the saved authenticator
   */
  UserAuthenticator save(UserAuthenticator authenticator);

  /**
   * Removes an authenticator.
   *
   * @param authenticator the authenticator
   */
  void delete(UserAuthenticator authenticator);

  /**
   * A person's authenticator, locked until the transaction ends, so of two requests with one code
   * the second sees that the first used it.
   *
   * @param userId the person
   * @return the authenticator, confirmed or not, or empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from UserAuthenticator a where a.userId = :userId")
  Optional<UserAuthenticator> findLockedByUserId(UUID userId);

  /**
   * Whether a person has a confirmed authenticator.
   *
   * @param userId the person
   * @return true once confirmed
   */
  boolean existsByUserIdAndConfirmedAtIsNotNull(UUID userId);

  /**
   * The restaurant's authenticators, locked, for re-encryption after a key rotation.
   *
   * @return the authenticators
   */
  @BoundedResult("at most one row per staff member of one restaurant")
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from UserAuthenticator a order by a.id")
  List<UserAuthenticator> findAllLocked();
}
