package dev.manish.dishpatch.coupon.infrastructure;

import dev.manish.dishpatch.coupon.domain.AutomaticDiscount;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.repository.Repository;

/** Reads and saves the discounts without a code of the current tenant. */
public interface AutomaticDiscountRepository extends Repository<AutomaticDiscount, UUID> {

  /**
   * Saves a discount and writes the change now, so a missing target shows here.
   *
   * @param discount the discount
   * @return the saved discount
   */
  AutomaticDiscount saveAndFlush(AutomaticDiscount discount);

  /**
   * Finds a discount with its targets.
   *
   * @param id the discount
   * @return the discount, or empty when the tenant has none with that id
   */
  @EntityGraph(attributePaths = "targets")
  Optional<AutomaticDiscount> findById(UUID id);

  /**
   * Every discount that is switched on, with its targets.
   *
   * @return the discounts
   */
  @BoundedResult("at most 50 are switched on")
  @EntityGraph(attributePaths = "targets")
  List<AutomaticDiscount> findByArchivedAtIsNull();

  /**
   * Some discounts, switched on or not, with their targets.
   *
   * @param ids the discounts
   * @return those that exist
   */
  @BoundedResult("one row for each id asked for, those that one order got")
  @EntityGraph(attributePaths = "targets")
  List<AutomaticDiscount> findByIdIn(Collection<UUID> ids);

  /**
   * How many discounts are switched on.
   *
   * @return the count
   */
  long countByArchivedAtIsNull();

  /**
   * Pages the discounts that are switched on, by name.
   *
   * @param pageable the page
   * @return one page
   */
  Page<AutomaticDiscount> findByArchivedAtIsNullOrderByNameAscIdAsc(Pageable pageable);

  /**
   * Pages the discounts that are switched off, by name.
   *
   * @param pageable the page
   * @return one page
   */
  Page<AutomaticDiscount> findByArchivedAtIsNotNullOrderByNameAscIdAsc(Pageable pageable);
}
