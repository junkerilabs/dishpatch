package dev.manish.dishpatch.coupon.infrastructure;

import dev.manish.dishpatch.coupon.domain.Coupon;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves the current tenant's coupons. */
public interface CouponRepository extends Repository<Coupon, UUID> {

  /**
   * Saves a new or changed coupon with its limits.
   *
   * @param coupon the coupon
   * @return the saved coupon
   */
  Coupon save(Coupon coupon);

  /**
   * Saves a coupon and writes the change now, so a duplicate code or a missing target shows here.
   *
   * @param coupon the coupon
   * @return the saved coupon
   */
  Coupon saveAndFlush(Coupon coupon);

  /**
   * Finds a coupon with its limits.
   *
   * @param id the coupon
   * @return the coupon, or empty when the tenant has none with that id
   */
  @EntityGraph(attributePaths = "scopes")
  Optional<Coupon> findById(UUID id);

  /**
   * Finds a coupon by its code without regard to case, with its limits, through the unique index on
   * the lower-cased code.
   *
   * @param code the code, already stripped of surrounding spaces
   * @return the coupon, or empty when there is none
   */
  @EntityGraph(attributePaths = "scopes")
  @Query("select c from Coupon c where lower(c.code) = lower(:code)")
  Optional<Coupon> findByCode(@Param("code") String code);

  /**
   * Pages the coupons orders can use, by code, without the codes for one guest.
   *
   * @param pageable the page
   * @return one page
   */
  Page<Coupon> findByArchivedAtIsNullAndGuestEmailIsNullOrderByCodeAsc(Pageable pageable);

  /**
   * Pages the archived coupons, by code.
   *
   * @param pageable the page
   * @return one page
   */
  Page<Coupon> findByArchivedAtIsNotNullAndGuestEmailIsNullOrderByCodeAsc(Pageable pageable);
}
