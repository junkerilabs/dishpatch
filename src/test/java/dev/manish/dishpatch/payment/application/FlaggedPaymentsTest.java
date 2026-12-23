package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

class FlaggedPaymentsTest {

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");
  private final UUID locationId = UUID.randomUUID();
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final FlaggedPayments queue =
      new FlaggedPayments(payments, events, Clock.fixed(NOW, ZoneOffset.UTC));
  private final StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(locationId));
  private final StaffMember owner = StaffMember.owner(UUID.randomUUID());

  @Test
  void list_showsReasonAndAge_scopedToTheManagersLocations() {
    Payment payment = flagged(locationId);
    when(payments.findByFlagReasonIsNotNullAndFlagResolvedAtIsNullAndLocationIdIn(any(), any()))
        .thenReturn(new PageImpl<>(List.of(payment)));

    var page = queue.list(manager, PageRequest.of(0, 50));

    assertThat(page.getContent())
        .singleElement()
        .satisfies(row -> {
          assertThat(row.flagReason()).isEqualTo("Amount mismatch");
          assertThat(row.ageSeconds()).isEqualTo(3600);
        });
  }

  @Test
  void list_managerWithNoLocations_seesAnEmptyQueue() {
    StaffMember nowhere = StaffMember.at(UUID.randomUUID(), Set.of());

    assertThat(queue.list(nowhere, PageRequest.of(0, 50)).getContent()).isEmpty();
  }

  @Test
  void resolve_recordsWhoAndHow_andAudits() {
    Payment payment = flagged(locationId);
    when(payments.findById(payment.getId())).thenReturn(Optional.of(payment));

    queue.resolve(payment.getId(), "Refunded the customer", manager);

    assertThat(payment.hasOpenFlag()).isFalse();
    assertThat(payment.getFlagResolution()).contains("Refunded the customer");
    assertThat(payment.getFlagResolvedBy()).contains(manager.userId());
    assertThat(payment.getFlagResolvedAt()).contains(NOW);
    verify(events)
        .publishEvent(
            new AuditEvent(
                "PAYMENT_FLAG_RESOLVED",
                AuditEvent.Outcome.SUCCESS,
                manager.userId(),
                "payment",
                payment.getId().toString()));
    // A resolved flag cannot be resolved again.
    assertThatThrownBy(() -> queue.resolve(payment.getId(), "Again", owner))
        .isInstanceOf(DomainException.class);
  }

  @Test
  void resolve_elsewhereOrMissing_isNotFound() {
    Payment payment = flagged(UUID.randomUUID());
    when(payments.findById(payment.getId())).thenReturn(Optional.of(payment));

    assertThatThrownBy(() -> queue.resolve(payment.getId(), "Done", manager))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    assertThat(payment.hasOpenFlag()).isTrue();
  }

  @Test
  void aNewFlagAfterResolution_reopensThePayment() {
    Payment payment = flagged(locationId);
    payment.resolveFlag("Done", manager.userId(), NOW);
    assertThat(payment.flag("Disputed", NOW)).isTrue();
    assertThat(payment.hasOpenFlag()).isTrue();
    assertThat(payment.getFlagResolution()).isEmpty();
  }

  @Test
  void theSameReportAfterResolution_doesNotReopenThePayment() {
    Payment payment = flagged(locationId);
    payment.resolveFlag("Done", manager.userId(), NOW);

    assertThat(payment.flag("Amount mismatch", NOW.plusSeconds(60))).isFalse();
    assertThat(payment.hasOpenFlag()).isFalse();
    assertThat(payment.getFlagResolution()).contains("Done");
  }

  @Test
  void theSameDisputeAfterResolution_doesNotReopenThePayment() {
    Payment payment = flagged(locationId);
    payment.flagDispute("Disputed by the customer", NOW);
    payment.resolveFlag("Done", manager.userId(), NOW);

    assertThat(payment.flagDispute("Disputed by the customer", NOW.plusSeconds(60))).isFalse();
    assertThat(payment.hasOpenFlag()).isFalse();
  }

  private Payment flagged(UUID location) {
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(),
            location,
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("2.50", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    payment.flag("Amount mismatch", NOW.minusSeconds(3600));
    return payment;
  }
}
