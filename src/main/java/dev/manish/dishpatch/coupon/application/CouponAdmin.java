package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.domain.Coupon;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates, changes, archives and restores coupons for owners (KAN-101). Every change is audited.
 */
@Service
public class CouponAdmin {

  private static final String CODE_INDEX = "uq_coupons_tenant_id_lower_code";

  private final CouponRepository coupons;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param coupons reads and saves coupons
   * @param events publishes audit events
   * @param clock the time a coupon is archived
   */
  public CouponAdmin(CouponRepository coupons, ApplicationEventPublisher events, Clock clock) {
    this.coupons = coupons;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Pages the coupons orders can use, or the archived ones, by code. Codes that automatic emails
   * gave to one guest each stay out.
   *
   * @param archived true for archived coupons
   * @param pageable the page
   * @return one page
   */
  @Transactional(readOnly = true)
  public Page<Coupon> list(boolean archived, Pageable pageable) {
    Page<Coupon> page =
        archived
            ? coupons.findByArchivedAtIsNotNullAndGuestEmailIsNullOrderByCodeAsc(pageable)
            : coupons.findByArchivedAtIsNullAndGuestEmailIsNullOrderByCodeAsc(pageable);
    page.forEach(Coupon::scopes); // loads the limits in batches while the session is open
    return page;
  }

  /**
   * Finds one coupon.
   *
   * @param couponId the coupon
   * @return the coupon
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when there is none
   */
  @Transactional(readOnly = true)
  public Coupon get(UUID couponId) {
    return find(couponId);
  }

  /**
   * The coupon with a code, archived or not.
   *
   * @param code the code, in any case
   * @return the coupon with its limits
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when there is none
   */
  @Transactional(readOnly = true)
  public Coupon byCode(String code) {
    return coupons
        .findByCode(code.strip())
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No coupon has this code."));
  }

  /**
   * Creates a coupon orders can use within its dates.
   *
   * @param draft the coupon
   * @return the saved coupon
   * @throws DomainException with {@link CouponErrorCode#COUPON_CODE_TAKEN} or {@link
   *     CouponErrorCode#COUPON_TARGET_NOT_FOUND}
   */
  @Transactional
  public Coupon create(CouponDraft draft) {
    Coupon coupon =
        save(Coupon.create(draft.code(), draft.description(), draft.terms(), draft.scopes()));
    audit("COUPON_CREATED", coupon);
    return coupon;
  }

  /**
   * Replaces a coupon's code, terms and limits.
   *
   * @param couponId the coupon
   * @param precondition the version the caller last read
   * @param draft the coupon as it should be
   * @return the changed coupon
   */
  @Transactional
  public Coupon update(UUID couponId, IfMatch precondition, CouponDraft draft) {
    Coupon coupon = editable(couponId, precondition);
    coupon.change(draft.code(), draft.description(), draft.terms(), draft.scopes());
    Coupon saved = save(coupon);
    audit("COUPON_CHANGED", saved);
    return saved;
  }

  /**
   * Archives a coupon, so no order can use it. Archiving an archived coupon changes nothing.
   *
   * @param couponId the coupon
   * @param precondition the version the caller last read
   * @return the archived coupon
   */
  @Transactional
  public Coupon archive(UUID couponId, IfMatch precondition) {
    Coupon coupon = editable(couponId, precondition);
    if (coupon.isArchived()) {
      return coupon;
    }
    coupon.archive(clock.instant());
    Coupon saved = save(coupon);
    audit("COUPON_ARCHIVED", saved);
    return saved;
  }

  /**
   * Brings an archived coupon back. Restoring a coupon that is not archived changes nothing.
   *
   * @param couponId the coupon
   * @param precondition the version the caller last read
   * @return the restored coupon
   */
  @Transactional
  public Coupon restore(UUID couponId, IfMatch precondition) {
    Coupon coupon = editable(couponId, precondition);
    if (!coupon.isArchived()) {
      return coupon;
    }
    coupon.restore();
    Coupon saved = save(coupon);
    audit("COUPON_RESTORED", saved);
    return saved;
  }

  private Coupon editable(UUID couponId, IfMatch precondition) {
    Coupon coupon = find(couponId);
    precondition.check(coupon.getVersion());
    return coupon;
  }

  private Coupon find(UUID couponId) {
    return coupons
        .findById(couponId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such coupon."));
  }

  /**
   * Saves now, so the database's own checks answer: a code already in use, in any case, or a
   * location, customer, item or category that does not exist.
   */
  private Coupon save(Coupon coupon) {
    try {
      return coupons.saveAndFlush(coupon);
    } catch (DataIntegrityViolationException e) {
      String constraint =
          e.getCause() instanceof ConstraintViolationException violation
              ? violation.getConstraintName()
              : null;
      if (CODE_INDEX.equals(constraint)) {
        throw new DomainException(
            CouponErrorCode.COUPON_CODE_TAKEN, "Another coupon already uses this code.");
      }
      if (constraint != null && constraint.startsWith("fk_coupon")) {
        throw new DomainException(
            CouponErrorCode.COUPON_TARGET_NOT_FOUND,
            "A location, customer, item or category the coupon names does not exist.");
      }
      throw e;
    }
  }

  private void audit(String action, Coupon coupon) {
    events.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, null, "coupon", coupon.getId().toString()));
  }
}
