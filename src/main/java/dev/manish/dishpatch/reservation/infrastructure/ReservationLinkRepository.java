package dev.manish.dishpatch.reservation.infrastructure;

import dev.manish.dishpatch.reservation.domain.ReservationLink;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Saves and finds the links that open reservations, in the bound tenant. */
public interface ReservationLinkRepository extends Repository<ReservationLink, UUID> {

  /**
   * Saves a new link.
   *
   * @param link the link
   * @return the saved link
   */
  ReservationLink save(ReservationLink link);

  /**
   * Finds the link with a token's hash.
   *
   * @param tokenHash the SHA-256 hash of the link's token
   * @return the link, or empty when the tenant has none with that hash
   */
  Optional<ReservationLink> findByTokenHash(String tokenHash);
}
