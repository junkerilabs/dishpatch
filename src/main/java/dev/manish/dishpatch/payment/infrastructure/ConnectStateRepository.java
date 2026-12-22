package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.ConnectState;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Single-use OAuth states for connecting an existing Stripe account (KAN-220). */
public interface ConnectStateRepository extends Repository<ConnectState, UUID> {

  /**
   * Saves a state and writes it now.
   *
   * @param state the state
   * @return the saved state
   */
  ConnectState saveAndFlush(ConnectState state);

  /**
   * Finds a state of the current tenant by its hash.
   *
   * @param tokenHash the SHA-256 hash of the value
   * @return the state
   */
  Optional<ConnectState> findByTokenHash(String tokenHash);
}
