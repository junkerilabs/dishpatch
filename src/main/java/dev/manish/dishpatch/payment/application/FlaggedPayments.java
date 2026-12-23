package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The flagged-payments queue for staff (KAN-257): payments whose provider report did not match, was
 * disputed, or arrived after cancellation, with why and how long they have waited. Managers see
 * their own locations, owners everywhere. Resolving records who dealt with it and how, and is
 * audited; a new flag with a different reason reopens it, while the same report again does not.
 */
@Service
public class FlaggedPayments {

  private final PaymentRepository payments;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param payments reads and saves payments
   * @param events publishes audit events
   * @param clock dates resolutions and flag ages
   */
  FlaggedPayments(PaymentRepository payments, ApplicationEventPublisher events, Clock clock) {
    this.payments = payments;
    this.events = events;
    this.clock = clock;
  }

  /**
   * One page of the queue the caller may see.
   *
   * @param staff who is asking
   * @param pageable the page and sort
   * @return flagged payments, with flag age
   */
  @Transactional(readOnly = true)
  public Page<FlaggedPayment> list(StaffMember staff, Pageable pageable) {
    if (!staff.everyLocation() && staff.locationIds().isEmpty()) {
      return Page.empty(pageable);
    }
    Page<Payment> page =
        staff.everyLocation()
            ? payments.findByFlagReasonIsNotNullAndFlagResolvedAtIsNull(pageable)
            : payments.findByFlagReasonIsNotNullAndFlagResolvedAtIsNullAndLocationIdIn(
                staff.locationIds(), pageable);
    return page.map(payment -> FlaggedPayment.of(payment, clock.instant()));
  }

  /**
   * Resolves one payment's flag.
   *
   * @param paymentId the payment
   * @param resolution what staff did
   * @param staff who is resolving
   * @return the payment as resolved
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the payment is not the
   *     caller's to see, or has no open flag
   */
  @Transactional
  public FlaggedPayment resolve(UUID paymentId, String resolution, StaffMember staff) {
    Payment payment =
        payments
            .findById(paymentId)
            .filter(found -> staff.worksAt(found.getLocationId()))
            .filter(Payment::hasOpenFlag)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such payment."));
    payment.resolveFlag(resolution, staff.userId(), clock.instant());
    payments.saveAndFlush(payment);
    events.publishEvent(
        new AuditEvent(
            "PAYMENT_FLAG_RESOLVED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "payment",
            payment.getId().toString()));
    return FlaggedPayment.of(payment, clock.instant());
  }

  /**
   * One flagged payment as staff see it.
   *
   * @param paymentId the payment
   * @param orderId its order
   * @param locationId its location
   * @param status where the payment stands
   * @param amount what it collects
   * @param flagReason why it was flagged
   * @param flaggedAt when
   * @param ageSeconds how long the flag has waited
   */
  public record FlaggedPayment(
      UUID paymentId,
      UUID orderId,
      UUID locationId,
      String status,
      Money amount,
      String flagReason,
      Instant flaggedAt,
      long ageSeconds) {

    static FlaggedPayment of(Payment payment, Instant now) {
      Instant flaggedAt = payment.getFlaggedAt().orElse(now);
      return new FlaggedPayment(
          payment.getId(),
          payment.getOrderId(),
          payment.getLocationId(),
          payment.getStatus().name(),
          payment.getAmount(),
          payment.getFlagReason().orElse(""),
          flaggedAt,
          Math.max(0, Duration.between(flaggedAt, now).toSeconds()));
    }
  }
}
