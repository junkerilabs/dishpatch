package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.UserRecoveryCode;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Staff members' unused recovery codes (KAN-182). */
public interface UserRecoveryCodeRepository extends Repository<UserRecoveryCode, UUID> {

  /**
   * Saves new codes.
   *
   * @param codes the codes
   * @return the saved codes
   */
  @BoundedResult("a person has ten recovery codes")
  List<UserRecoveryCode> saveAll(Iterable<UserRecoveryCode> codes);

  /**
   * A person's unused codes.
   *
   * @param userId the person
   * @return the codes
   */
  @BoundedResult("a person has ten recovery codes")
  List<UserRecoveryCode> findByUserId(UUID userId);

  /**
   * How many unused codes a person has.
   *
   * @param userId the person
   * @return the count
   */
  int countByUserId(UUID userId);

  /**
   * Removes a used code.
   *
   * @param code the code
   */
  void delete(UserRecoveryCode code);

  /**
   * Removes all of a person's codes.
   *
   * @param codes the codes
   */
  void deleteAll(Iterable<UserRecoveryCode> codes);
}
