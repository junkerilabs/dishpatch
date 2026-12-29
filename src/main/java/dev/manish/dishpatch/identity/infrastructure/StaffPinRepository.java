package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.StaffPin;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and writes the current tenant's staff PINs. */
public interface StaffPinRepository extends Repository<StaffPin, UUID> {

  /**
   * Saves a PIN and writes it now, so one someone else took at the same moment fails here.
   *
   * @param pin the PIN
   * @return the saved PIN
   */
  StaffPin saveAndFlush(StaffPin pin);

  /**
   * A person's PIN.
   *
   * @param userId the person
   * @return the PIN, or empty when they have none
   */
  Optional<StaffPin> findByUserId(UUID userId);

  /**
   * The PIN with a hash, and whose it is, with their roles.
   *
   * @param pinHash the keyed hash of the digits
   * @return the PIN, or empty when nobody has it
   */
  @EntityGraph(attributePaths = {"user", "user.roles"})
  Optional<StaffPin> findByPinHash(String pinHash);

  /**
   * The PINs that open a till at a location: those of active staff who work there, and of active
   * owners.
   *
   * @param locationId the location
   * @return the PINs and whose they are, by name
   */
  @BoundedResult("the people who work at one location")
  @EntityGraph(attributePaths = {"user", "user.roles"})
  @Query(
      """
      select p from StaffPin p join p.user u
      where u.status = dev.manish.dishpatch.identity.domain.UserStatus.ACTIVE
        and (exists (select o from UserRole o where o.user = u
            and o.role = dev.manish.dishpatch.identity.domain.Role.OWNER)
          or (exists (select w from UserLocation w
              where w.userId = u.id and w.locationId = :locationId)
            and exists (select s from UserRole s where s.user = u
              and s.role <> dev.manish.dishpatch.identity.domain.Role.CUSTOMER)))
      order by u.name, u.id
      """)
  List<StaffPin> findForLocation(@Param("locationId") UUID locationId);
}
