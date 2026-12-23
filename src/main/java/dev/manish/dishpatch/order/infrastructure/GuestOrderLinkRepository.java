package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.GuestOrderLink;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Saves and finds the links that open guests' orders (KAN-208), in the bound tenant. */
public interface GuestOrderLinkRepository extends Repository<GuestOrderLink, UUID> {

  /**
   * Saves a new link.
   *
   * @param link the link
   * @return the saved link
   */
  GuestOrderLink save(GuestOrderLink link);

  /**
   * Finds the link with a token's hash.
   *
   * @param tokenHash the SHA-256 hash of the link's token
   * @return the link, or empty when the tenant has none with that hash
   */
  Optional<GuestOrderLink> findByTokenHash(String tokenHash);
}
