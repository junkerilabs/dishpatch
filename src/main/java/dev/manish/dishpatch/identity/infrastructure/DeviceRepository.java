package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.Device;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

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
   * A paired device, locked until the transaction ends, so wrong PINs entered at the same moment
   * all count.
   *
   * @param id the device
   * @return the device, or empty when it is unknown or was unpaired
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select d from Device d where d.id = :id and d.unpairedAt is null")
  Optional<Device> lockPaired(@Param("id") UUID id);

  /**
   * Whether a device is still paired.
   *
   * @param id the device
   * @return true until it is unpaired
   */
  boolean existsByIdAndUnpairedAtIsNull(UUID id);
}
