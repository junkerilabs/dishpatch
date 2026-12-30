package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves the current tenant's printers. */
public interface PrinterRepository extends Repository<Printer, UUID> {

  /**
   * Saves a printer and writes it at once, so a duplicate CPU id or a missing location is found
   * here rather than at commit.
   *
   * @param printer the printer
   * @return the saved printer
   */
  Printer saveAndFlush(Printer printer);

  /**
   * Pages a location's printers.
   *
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of printers
   */
  Page<Printer> findByLocationId(UUID locationId, Pageable pageable);

  /**
   * A location's printers, claimed or not, for choosing where an order's documents print (KAN-290).
   *
   * @param locationId the location
   * @return the printers
   */
  @BoundedResult("one location's printers, a few at a counter and in a kitchen")
  List<Printer> findAllByLocationId(UUID locationId);

  /**
   * The printers a till's cash drawer is plugged into (KAN-377).
   *
   * @param locationId the location
   * @param drawerDeviceId the till
   * @return the printers, claimed or not
   */
  @BoundedResult("one till has one drawer, plugged into one printer")
  List<Printer> findAllByLocationIdAndDrawerDeviceId(UUID locationId, UUID drawerDeviceId);

  /**
   * Reads one of a location's printers.
   *
   * @param id the printer id
   * @param locationId the location it must belong to
   * @return the printer, or empty if the location has no such printer
   */
  Optional<Printer> findByIdAndLocationId(UUID id, UUID locationId);

  /**
   * Reads one of a location's printers and locks its row until the transaction ends, so a claim and
   * a new claim code never overwrite each other or count the same wrong guess twice (KAN-269).
   *
   * @param id the printer id
   * @param locationId the location it must belong to
   * @return the printer, or empty if the location has no such printer
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Printer p where p.id = :id and p.locationId = :locationId")
  Optional<Printer> lockByIdAndLocationId(
      @Param("id") UUID id, @Param("locationId") UUID locationId);

  /**
   * Removes a printer.
   *
   * @param printer the printer
   */
  void delete(Printer printer);
}
