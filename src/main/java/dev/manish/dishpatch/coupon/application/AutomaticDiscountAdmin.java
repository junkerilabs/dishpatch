package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.domain.AutomaticDiscount;
import dev.manish.dishpatch.coupon.infrastructure.AutomaticDiscountRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates, changes and switches off discounts without a code for owners. Every change is audited.
 */
@Service
public class AutomaticDiscountAdmin {

  /** So many at most are switched on, because every order is checked against each of them. */
  static final int MOST_ON = 50;

  private final AutomaticDiscountRepository discounts;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param discounts reads and saves the discounts
   * @param events publishes audit events
   * @param clock the time of a change, from which on it counts
   */
  public AutomaticDiscountAdmin(
      AutomaticDiscountRepository discounts, ApplicationEventPublisher events, Clock clock) {
    this.discounts = discounts;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Pages the discounts that are switched on, or those that are off, by name.
   *
   * @param archived true for those that are off
   * @param pageable the page
   * @return one page
   */
  @Transactional(readOnly = true)
  public Page<AutomaticDiscount> list(boolean archived, Pageable pageable) {
    Page<AutomaticDiscount> page =
        archived
            ? discounts.findByArchivedAtIsNotNullOrderByNameAscIdAsc(pageable)
            : discounts.findByArchivedAtIsNullOrderByNameAscIdAsc(pageable);
    page.forEach(AutomaticDiscount::draft); // loads the targets while the session is open
    return page;
  }

  /**
   * Finds one discount.
   *
   * @param id the discount
   * @return the discount
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when there is none
   */
  @Transactional(readOnly = true)
  public AutomaticDiscount get(UUID id) {
    return find(id);
  }

  /**
   * Creates a discount that is switched on.
   *
   * @param draft makes the discount, given the time from which on it counts
   * @return the saved discount
   * @throws DomainException with {@link CouponErrorCode#DISCOUNT_TERMS_INVALID}, also for too many
   *     at once, or {@link CouponErrorCode#DISCOUNT_TARGET_NOT_FOUND}
   */
  @Transactional
  public AutomaticDiscount create(Function<Instant, AutomaticDiscount.Draft> draft) {
    requireRoom();
    AutomaticDiscount discount = save(AutomaticDiscount.create(draft.apply(clock.instant())));
    audit("DISCOUNT_CREATED", discount);
    return discount;
  }

  /**
   * Replaces everything about a discount. What was ordered before keeps what it got.
   *
   * @param id the discount
   * @param precondition the version the caller last read
   * @param draft makes the discount as it is to be, given the time from which on it counts
   * @return the changed discount
   */
  @Transactional
  public AutomaticDiscount update(
      UUID id, IfMatch precondition, Function<Instant, AutomaticDiscount.Draft> draft) {
    AutomaticDiscount discount = editable(id, precondition);
    discount.change(draft.apply(clock.instant()));
    return saved(discount, "DISCOUNT_CHANGED");
  }

  /**
   * Switches a discount off. One that is off stays as it is.
   *
   * @param id the discount
   * @param precondition the version the caller last read
   * @return the discount
   */
  @Transactional
  public AutomaticDiscount archive(UUID id, IfMatch precondition) {
    AutomaticDiscount discount = editable(id, precondition);
    if (discount.getArchivedAt().isPresent()) {
      return discount;
    }
    discount.archive(clock.instant());
    return saved(discount, "DISCOUNT_ARCHIVED");
  }

  /**
   * Switches a discount on again. One that is on stays as it is.
   *
   * @param id the discount
   * @param precondition the version the caller last read
   * @return the discount
   */
  @Transactional
  public AutomaticDiscount restore(UUID id, IfMatch precondition) {
    AutomaticDiscount discount = editable(id, precondition);
    if (discount.getArchivedAt().isEmpty()) {
      return discount;
    }
    requireRoom();
    discount.restore(clock.instant());
    return saved(discount, "DISCOUNT_RESTORED");
  }

  private void requireRoom() {
    if (discounts.countByArchivedAtIsNull() >= MOST_ON) {
      throw new DomainException(
          CouponErrorCode.DISCOUNT_TERMS_INVALID,
          "At most %d discounts can be on. Switch one off first.".formatted(MOST_ON));
    }
  }

  private AutomaticDiscount editable(UUID id, IfMatch precondition) {
    AutomaticDiscount discount = find(id);
    precondition.check(discount.getVersion());
    return discount;
  }

  private AutomaticDiscount find(UUID id) {
    return discounts
        .findById(id)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such discount."));
  }

  private AutomaticDiscount saved(AutomaticDiscount discount, String action) {
    AutomaticDiscount saved = save(discount);
    audit(action, saved);
    return saved;
  }

  /** Saves now, so the database's own checks answer for a target that does not exist. */
  private AutomaticDiscount save(AutomaticDiscount discount) {
    try {
      return discounts.saveAndFlush(discount);
    } catch (DataIntegrityViolationException e) {
      if (e.getCause() instanceof ConstraintViolationException violation
          && violation.getConstraintName() != null
          && violation.getConstraintName().startsWith("fk_automatic_discount")) {
        throw new DomainException(
            CouponErrorCode.DISCOUNT_TARGET_NOT_FOUND,
            "A location, item or category the discount names does not exist.");
      }
      throw e;
    }
  }

  private void audit(String action, AutomaticDiscount discount) {
    events.publishEvent(
        new AuditEvent(
            action,
            AuditEvent.Outcome.SUCCESS,
            null,
            "automatic_discount",
            discount.getId().toString()));
  }
}
