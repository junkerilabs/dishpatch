package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.domain.CouponRedemption;
import dev.manish.dishpatch.coupon.domain.CouponStats;
import dev.manish.dishpatch.coupon.infrastructure.CouponRedemptionRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponUses;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.ReportTransaction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** How each coupon performs, for owners (KAN-211): counts, the uses page by page and an export. */
@Service
public class CouponReports {

  /** The most uses one export holds, newest first. */
  public static final int EXPORT_LIMIT = 10_000;

  private final CouponRepository coupons;
  private final CouponRedemptionRepository redemptions;
  private final CouponUses uses;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param coupons checks the coupon exists
   * @param redemptions reads coupon uses
   * @param uses adds up coupon uses
   * @param events publishes the export's audit event
   */
  public CouponReports(
      CouponRepository coupons,
      CouponRedemptionRepository redemptions,
      CouponUses uses,
      ApplicationEventPublisher events) {
    this.coupons = coupons;
    this.redemptions = redemptions;
    this.uses = uses;
    this.events = events;
  }

  /**
   * Counts a coupon's uses by status and adds up the discount paid orders kept.
   *
   * @param couponId the coupon
   * @return the stats
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when there is no such coupon
   */
  @ReportTransaction
  public CouponStats stats(UUID couponId) {
    requireCoupon(couponId);
    return uses.stats(couponId);
  }

  /**
   * Pages a coupon's uses, newest first.
   *
   * @param couponId the coupon
   * @param position where the page starts
   * @param size the most uses on the page
   * @return the page
   */
  @Transactional(readOnly = true)
  public Window<CouponRedemption> uses(UUID couponId, ScrollPosition position, int size) {
    requireCoupon(couponId);
    return redemptions.findByCouponIdOrderByCreatedAtDescIdDesc(couponId, position, Limit.of(size));
  }

  /**
   * Reads a coupon's newest uses for an export, at most {@link #EXPORT_LIMIT}, and audits it.
   *
   * @param couponId the coupon
   * @return the uses, newest first
   */
  @Transactional
  public List<CouponRedemption> export(UUID couponId) {
    requireCoupon(couponId);
    List<CouponRedemption> rows =
        redemptions.findByCouponIdOrderByCreatedAtDescIdDesc(couponId, Limit.of(EXPORT_LIMIT));
    events.publishEvent(
        new AuditEvent(
            "COUPON_USES_EXPORTED",
            AuditEvent.Outcome.SUCCESS,
            null,
            "coupon",
            couponId.toString()));
    return rows;
  }

  private void requireCoupon(UUID couponId) {
    if (coupons.findById(couponId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such coupon.");
    }
  }
}
