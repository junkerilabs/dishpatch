package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.UserPasskey;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** People's passkeys (KAN-190). */
public interface UserPasskeyRepository extends Repository<UserPasskey, UUID> {

  /**
   * Saves a passkey and writes it now, so a duplicate is refused here.
   *
   * @param passkey the passkey
   * @return the saved passkey
   */
  UserPasskey saveAndFlush(UserPasskey passkey);

  /**
   * Finds the passkey a browser presented, locked until the transaction ends, so two uses with one
   * counter value cannot both pass.
   *
   * @param credentialId the credential id
   * @return the passkey, or empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from UserPasskey p where p.credentialId = :credentialId")
  Optional<UserPasskey> findLockedByCredentialId(byte[] credentialId);

  /**
   * A person's passkeys, oldest first.
   *
   * @param userId the person
   * @return the passkeys
   */
  @BoundedResult("a person has at most ten passkeys")
  @Query("select p from UserPasskey p where p.userId = :userId order by p.createdAt, p.id")
  List<UserPasskey> findByUserId(UUID userId);

  /**
   * One of a person's passkeys.
   *
   * @param id the passkey
   * @param userId the person
   * @return the passkey, or empty when it is not theirs
   */
  Optional<UserPasskey> findByIdAndUserId(UUID id, UUID userId);

  /**
   * Removes a passkey.
   *
   * @param passkey the passkey
   */
  void delete(UserPasskey passkey);
}
