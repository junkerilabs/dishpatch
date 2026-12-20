package dev.manish.dishpatch.coupon.infrastructure;

import dev.manish.dishpatch.coupon.domain.Coupon;
import java.util.Optional;
import java.util.UUID;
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
   * Finds a coupon by its code without regard to case, with its limits, through the unique index on
   * the lower-cased code.
   *
   * @param code the code, already stripped of surrounding spaces
   * @return the coupon, or empty when there is none
   */
  @EntityGraph(attributePaths = "scopes")
  @Query("select c from Coupon c where lower(c.code) = lower(:code)")
  Optional<Coupon> findByCode(@Param("code") String code);
}
