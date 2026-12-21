package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.GeocodedAddress;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves stored geocoding answers in the current tenant. */
public interface GeocodedAddressRepository extends Repository<GeocodedAddress, UUID> {

  /**
   * Saves a new or refreshed answer and writes it now.
   *
   * @param address the answer
   * @return the saved answer
   */
  GeocodedAddress saveAndFlush(GeocodedAddress address);

  /**
   * The stored answer for an address, fresh or not.
   *
   * @param normalizedAddress the normalized address
   * @return the answer, or empty when the address was never looked up or the row was cleaned up
   */
  Optional<GeocodedAddress> findByNormalizedAddress(String normalizedAddress);
}
