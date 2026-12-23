package dev.manish.dishpatch.coupon.infrastructure;

import dev.manish.dishpatch.coupon.domain.CouponRedemption;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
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

  /**
   * Pages a coupon's uses, newest first, from a position.
   *
   * @param couponId the coupon
   * @param position where the page starts
   * @param limit the most uses on the page
   * @return the page, which knows whether more follow
   */
  Window<CouponRedemption> findByCouponIdOrderByCreatedAtDescIdDesc(
      UUID couponId, ScrollPosition position, Limit limit);

  /**
   * A coupon's newest uses.
   *
   * @param couponId the coupon
   * @param limit the most uses to read
   * @return the uses, newest first
   */
  List<CouponRedemption> findByCouponIdOrderByCreatedAtDescIdDesc(UUID couponId, Limit limit);
}
