package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Reads the current tenant's loyalty members. Members are created by {@link MemberBalances}, never
 * saved new through here, and their points move only through the ledger; saving a member writes
 * only what staff or the member change, such as a tier override or opting out.
 */
public interface LoyaltyMemberRepository extends Repository<LoyaltyMember, UUID> {

  /**
   * Writes a change to a member at once, so a stale version fails here and the new version can be
   * sent back as the {@code ETag}.
   *
   * @param member the changed member
   * @return the saved member
   */
  LoyaltyMember saveAndFlush(LoyaltyMember member);

  /**
   * Finds a member by id.
   *
   * @param id the member's id
   * @return the member, or empty when the current tenant has none with that id
   */
  Optional<LoyaltyMember> findById(UUID id);

  /**
   * Finds the member a user is.
   *
   * @param userId the user's id
   * @return the member, or empty when the user is not a member
   */
  Optional<LoyaltyMember> findByUserId(UUID userId);
}
