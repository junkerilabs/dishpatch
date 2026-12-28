package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.application.FeeSplits.FeeSplit;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FeeSplitsTest {

  private static final UUID ORDER = UUID.randomUUID();
  private static final UUID LOCATION = UUID.randomUUID();
  private static final StaffMember OWNER = StaffMember.owner(UUID.randomUUID());

  private final PayableOrders orders = mock(PayableOrders.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final FeeSplits splits = new FeeSplits(orders, payments);

  @Test
  void paidOrder_usesTheProcessorsOwnFee_onceItIsKnown() {
    order(true, "1.00", "1.46");
    Payment payment = payment();

    assertThat(splits.of(ORDER, OWNER).estimated()).isTrue();
    assertThat(splits.of(ORDER, OWNER).restaurantReceives()).isEqualTo(usd("37.54"));

    payment.recordProcessingFee("txn_1", usd("1.50"));
    FeeSplit split = splits.of(ORDER, OWNER);

    assertThat(split.estimated()).isFalse();
    assertThat(split.total()).isEqualTo(usd("40.00"));
    assertThat(split.platformFee()).isEqualTo(usd("1.00"));
    assertThat(split.processingFee()).isEqualTo(usd("1.50"));
    assertThat(split.restaurantReceives()).isEqualTo(usd("37.50"));
  }

  @Test
  void unpaidCardOrder_isAnEstimate_andCashGoesToTheRestaurantWhole() {
    order(true, "1.00", "1.46");
    assertThat(splits.of(ORDER, OWNER).estimated()).isTrue();
    assertThat(splits.of(ORDER, OWNER).restaurantReceives()).isEqualTo(usd("37.54"));

    order(false, "0.00", "0.00");
    assertThat(splits.of(ORDER, OWNER).estimated()).isFalse();
    assertThat(splits.of(ORDER, OWNER).restaurantReceives()).isEqualTo(usd("40.00"));
  }

  @Test
  void orderElsewhereOrUnknown_isNotFound() {
    order(true, "1.00", "1.46");
    StaffMember elsewhere = StaffMember.managerAt(UUID.randomUUID(), Set.of(UUID.randomUUID()));

    assertNotFound(ORDER, elsewhere);
    assertNotFound(UUID.randomUUID(), OWNER);
  }

  private void assertNotFound(UUID orderId, StaffMember staff) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> splits.of(orderId, staff))
        .satisfies(e -> assertThat(e.code()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
  }

  private void order(boolean card, String platformFee, String processingFee) {
    when(orders.find(ORDER))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    ORDER,
                    LOCATION,
                    "MS-1",
                    Optional.empty(),
                    OrderStatus.CONFIRMED,
                    card,
                    false,
                    usd("40.00"),
                    usd(platformFee),
                    usd(processingFee))));
  }

  private Payment payment() {
    Payment payment =
        Payment.stripe(
            ORDER,
            LOCATION,
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            usd("40.00"),
            usd("1.00"),
            usd("1.46"));
    when(payments.readFirstByOrderIdAndStatusOrderByAttemptDesc(ORDER, PaymentStatus.SUCCEEDED))
        .thenReturn(Optional.of(payment));
    return payment;
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
