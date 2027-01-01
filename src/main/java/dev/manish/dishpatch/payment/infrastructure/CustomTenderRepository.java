package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.CustomTender;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves each location's own ways to pay. */
public interface CustomTenderRepository extends Repository<CustomTender, UUID> {

  /**
   * Saves one and writes it now.
   *
   * @param tender the way to pay
   * @return the saved row
   */
  CustomTender saveAndFlush(CustomTender tender);

  /**
   * A location's ways to pay in order, the hidden ones too.
   *
   * @param locationId the location
   * @return all of them
   */
  @BoundedResult("a location has at most 50")
  List<CustomTender> findByLocationIdOrderBySortOrderAscIdAsc(UUID locationId);

  /**
   * One that the location's tills offer now.
   *
   * @param id the way to pay
   * @param locationId the location
   * @return it, or empty when the location has none such or hid it
   */
  Optional<CustomTender> findByIdAndLocationIdAndShownIsTrue(UUID id, UUID locationId);

  /**
   * Some ways to pay.
   *
   * @param ids their ids
   * @return those that the tenant has
   */
  @BoundedResult("at most the payments of one order")
  List<CustomTender> findByIdIn(Collection<UUID> ids);
}
