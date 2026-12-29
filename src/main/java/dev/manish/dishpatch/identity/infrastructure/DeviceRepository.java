package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.Device;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Reads and writes the current tenant's paired devices. */
public interface DeviceRepository extends Repository<Device, UUID> {

  /**
   * Saves a device and writes it now, so its id can go into the answer.
   *
   * @param device the device
   * @return the saved device
   */
  Device saveAndFlush(Device device);

  /**
   * Pages the devices paired to a location, with who paired each.
   *
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of devices
   */
  @EntityGraph(attributePaths = "pairedBy")
  Page<Device> findByLocationIdAndUnpairedAtIsNull(UUID locationId, Pageable pageable);

  /**
   * One of the devices paired to a location.
   *
   * @param id the device
   * @param locationId the location it must be paired to
   * @return the device, or empty when the location has no such device paired
   */
  Optional<Device> findByIdAndLocationIdAndUnpairedAtIsNull(UUID id, UUID locationId);

  /**
   * A paired device, with who paired it.
   *
   * @param id the device
   * @return the device, or empty when it is unknown or was unpaired
   */
  @EntityGraph(attributePaths = "pairedBy")
  Optional<Device> findByIdAndUnpairedAtIsNull(UUID id);

  /**
   * The paired device that holds a credential, locked until the transaction ends, so noting that it
   * was seen never undoes unpairing it at the same moment.
   *
   * @param credentialHash the credential's hash
   * @return the device, or empty when it is unknown or was unpaired
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Device> findByCredentialHashAndUnpairedAtIsNull(String credentialHash);

  /**
   * Whether a device is still paired.
   *
   * @param id the device
   * @return true until it is unpaired
   */
  boolean existsByIdAndUnpairedAtIsNull(UUID id);
}
