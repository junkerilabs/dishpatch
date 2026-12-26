package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.order.OrderReferences;
import dev.manish.dishpatch.payment.DisputeNotices.DisputeNotice;
import dev.manish.dishpatch.payment.domain.Dispute;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.ReportedDispute;
import dev.manish.dishpatch.payment.infrastructure.DisputeRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

class LocationDisputesTest {

  private static final Instant DUE = Instant.parse("2027-01-04T23:59:59Z");
  private static final Instant NOW = Instant.parse("2026-12-26T10:00:00Z");
  private static final Pageable FIRST_PAGE = PageRequest.of(0, 50);

  private final UUID locationId = UUID.randomUUID();
  private final UUID orderId = UUID.randomUUID();
  private final DisputeRepository disputes = mock(DisputeRepository.class);
  private final Locations locations = mock(Locations.class);
  private final OrderReferences orders = mock(OrderReferences.class);
  private final LocationDisputes service = new LocationDisputes(disputes, locations, orders);
  private final StaffMember owner = StaffMember.owner(UUID.randomUUID());

  @BeforeEach
  void nameTheOrder() {
    when(orders.numbersOf(any())).thenReturn(Map.of(orderId, "MS-1"));
    when(disputes.findByLocationId(locationId, FIRST_PAGE)).thenReturn(Page.empty(FIRST_PAGE));
  }

  @Test
  void list_showsEachDisputeWithItsOrder() {
    Dispute dispute = dispute(DisputeStatus.NEEDS_RESPONSE);
    when(disputes.findByLocationId(locationId, FIRST_PAGE))
        .thenReturn(new PageImpl<>(List.of(dispute), FIRST_PAGE, 1));

    assertThat(service.list(locationId, owner, FIRST_PAGE).getContent())
        .singleElement()
        .satisfies(listed -> {
          assertThat(listed.orderId()).isEqualTo(orderId);
          assertThat(listed.orderNumber()).isEqualTo("MS-1");
          assertThat(listed.dispute().externalId()).isEqualTo("dp_1");
          assertThat(listed.dispute().status()).isEqualTo(DisputeStatus.NEEDS_RESPONSE);
          assertThat(listed.dispute().evidenceDueBy()).contains(DUE);
        });
  }

  @Test
  void list_ofLocationWithoutDisputes_archivedOrNot_isEmpty() {
    when(locations.exists(locationId)).thenReturn(true);

    assertThat(service.list(locationId, owner, FIRST_PAGE)).isEmpty();
  }

  @Test
  void list_ofAnUnknownLocation_isNotFound() {
    refused(owner, PlatformErrorCode.NOT_FOUND);
  }

  @Test
  void list_forManagerOfAnotherLocation_isRefused() {
    refused(
        StaffMember.managerAt(UUID.randomUUID(), Set.of(UUID.randomUUID())),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
  }

  @Test
  void findOpen_tellsWhatToAnswerAndByWhen() {
    UUID disputeId = stored(DisputeStatus.WARNING_NEEDS_RESPONSE);

    assertThat(service.findOpen(disputeId))
        .contains(
            new DisputeNotice(
                locationId, "MS-1", Money.of("40.00", "USD"), true, Optional.of(DUE)));
  }

  @Test
  void findOpen_ofClosedOrUnknownDispute_isEmpty() {
    assertThat(service.findOpen(stored(DisputeStatus.WON))).isEmpty();
    assertThat(service.findOpen(UUID.randomUUID())).isEmpty();
  }

  private void refused(StaffMember staff, Object code) {
    assertThatThrownBy(() -> service.list(locationId, staff, FIRST_PAGE))
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private UUID stored(DisputeStatus status) {
    UUID id = UUID.randomUUID();
    when(disputes.findById(id)).thenReturn(Optional.of(dispute(status)));
    return id;
  }

  private Dispute dispute(DisputeStatus status) {
    Payment payment =
        Payment.stripe(
            orderId, locationId, 1, "pi_1", PaymentStatus.SUCCEEDED, Money.of("40.00", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    return Dispute.open(
        payment,
        new ReportedDispute(
            "dp_1",
            "pi_1",
            "ch_1",
            4000,
            Currency.getInstance("USD"),
            "fraudulent",
            status,
            Optional.of(DUE)),
        NOW);
  }
}
