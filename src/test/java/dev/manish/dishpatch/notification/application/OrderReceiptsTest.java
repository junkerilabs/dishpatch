package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class OrderReceiptsTest {

  private static final UUID ORDER = UUID.randomUUID();
  private static final UUID LOCATION = UUID.randomUUID();
  private static final StaffMember OWNER = StaffMember.owner(UUID.randomUUID());

  private final OrderLookup orders = mock(OrderLookup.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final OrderConfirmations confirmations = mock(OrderConfirmations.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final OrderReceipts receipts =
      new OrderReceipts(orders, locations, confirmations, events);

  @Test
  void resend_order_schedulesItsEmailAndIsAudited() {
    order(OrderView.Payment.CASH_DUE);

    receipts.resend(ORDER, OWNER);

    verify(confirmations).schedule(ORDER);
    verify(events).publishEvent(any(AuditEvent.class));
  }

  @Test
  void resend_orderElsewhereOrUnknown_isNotFound() {
    order(OrderView.Payment.CASH_DUE);
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));

    assertRefused(ORDER, elsewhere, OrderErrorCode.ORDER_NOT_FOUND);
    assertRefused(UUID.randomUUID(), OWNER, OrderErrorCode.ORDER_NOT_FOUND);
  }

  @Test
  void resend_beforeTheCardPayment_isRefused() {
    order(OrderView.Payment.AWAITING_CARD_PAYMENT);

    assertRefused(ORDER, OWNER, OrderErrorCode.ORDER_NOT_PAID);
  }

  @Test
  void resend_whereOrderEmailsAreOff_isRefused() {
    order(OrderView.Payment.CASH_DUE);
    LocationProfile quiet = mock(LocationProfile.class);
    when(locations.find(LOCATION)).thenReturn(Optional.of(quiet));

    assertRefused(ORDER, OWNER, NotificationErrorCode.ORDER_EMAILS_OFF);
  }

  private void order(OrderView.Payment payment) {
    OrderView order = mock(OrderView.class);
    when(order.locationId()).thenReturn(LOCATION);
    when(order.payment()).thenReturn(payment);
    when(orders.find(ORDER)).thenReturn(Optional.of(order));
  }

  private void assertRefused(UUID orderId, StaffMember staff, ErrorCode code) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> receipts.resend(orderId, staff))
        .satisfies(refusal -> assertThat(refusal.code()).isEqualTo(code));
    verifyNoInteractions(confirmations, events);
  }
}
