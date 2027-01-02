package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.OfferStopLink;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** The links that stop the bound restaurant's offers (KAN-514). */
public interface OfferStopLinkRepository extends Repository<OfferStopLink, UUID> {

  /**
   * Saves a link.
   *
   * @param link the link
   * @return the saved link
   */
  OfferStopLink save(OfferStopLink link);

  /**
   * Finds a link.
   *
   * @param tokenHash the hash of its token
   * @return the link, or empty
   */
  Optional<OfferStopLink> findByTokenHash(String tokenHash);

  /**
   * Points a person's links at their new address, so that an old email still stops the offers.
   *
   * @param from the address before
   * @param to the address now
   */
  @Modifying
  @Query("update OfferStopLink l set l.email = :to where l.email = :from")
  void moveTo(@Param("from") String from, @Param("to") String to);

  /**
   * Forgets a person's links.
   *
   * @param email their address
   */
  @Modifying
  @Query("delete from OfferStopLink l where l.email = :email")
  void forget(@Param("email") String email);
}
