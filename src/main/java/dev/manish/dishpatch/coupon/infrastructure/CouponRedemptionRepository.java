package dev.manish.dishpatch.coupon.infrastructure;

import dev.manish.dishpatch.coupon.domain.CouponRedemption;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's coupon uses. */
public interface CouponRedemptionRepository extends Repository<CouponRedemption, UUID> {

  /**
   * Saves a new or changed use.
   *
   * @param redemption the use
   * @return the saved use
   */
  CouponRedemption save(CouponRedemption redemption);

  /**
   * Finds the coupon use of an order; an order uses one coupon at most.
   *
   * @param orderId the order
   * @return the use, or empty when the order used no coupon
   */
  Optional<CouponRedemption> findByOrderId(UUID orderId);
}
