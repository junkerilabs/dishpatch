package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class GuestOrdersTest {

  private final OrderRepository orders = mock(OrderRepository.class);
  private final OrderStatusChangeRepository history = mock(OrderStatusChangeRepository.class);

  @Test
  void issueLink_keepsOnlyTheTokensHash_withoutSavingTheWholeOrder() {
    UUID order = UUID.randomUUID();
    when(orders.allowGuestLookup(eq(order), any())).thenReturn(1);

    String token = at(OrderFixtures.PLACED_AT).issueLink(order);

    assertThat(token).hasSize(43);
    verify(orders).allowGuestLookup(order, OpaqueTokens.hash(token));
    verify(orders, never()).saveAndFlush(any());
  }

  @Test
  void issueLink_forSignedInCustomersOrder_isRefused() {
    // The update matches no guest order, yet the order exists: a signed-in customer placed it.
    Order customers = guestOrder();
    when(orders.allowGuestLookup(eq(customers.getId()), any())).thenReturn(0);
    when(orders.findById(customers.getId())).thenReturn(Optional.of(customers));

    assertThatThrownBy(() -> at(OrderFixtures.PLACED_AT).issueLink(customers.getId()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void issueLink_forMissingOrder_isNotFound() {
    UUID missing = UUID.randomUUID();
    when(orders.allowGuestLookup(eq(missing), any())).thenReturn(0);
    when(orders.findById(missing)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> at(OrderFixtures.PLACED_AT).issueLink(missing))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(OrderErrorCode.ORDER_NOT_FOUND);
  }

  @Test
  void byNumber_matchesTheEmailInAnyCase_andMissesReadAsNotFound() {
    Order order = guestOrder();
    String email = OrderFixtures.GUEST_EMAIL;
    when(orders.findFirstByOrderNumberAndGuestEmailOrderByPlacedAtDesc("MS-1", email))
        .thenReturn(Optional.of(order));
    GuestOrders guests = at(OrderFixtures.PLACED_AT);

    Detail found = guests.byNumber(" MS-1 ", " %s ".formatted(email.toUpperCase(Locale.ROOT)));

    assertThat(found.order().id()).isEqualTo(order.getId());
    assertThatThrownBy(() -> guests.byNumber("MS-1", TestData.email()))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(OrderErrorCode.ORDER_NOT_FOUND);
  }

  @Test
  void byLink_opensTheOrderUntilTheLinkRunsOut() {
    Order order = guestOrder();
    when(orders.findByGuestLookupTokenHash(OpaqueTokens.hash("token")))
        .thenReturn(Optional.of(order));
    Instant lastMoment = OrderFixtures.PLACED_AT.plus(GuestOrders.LINK_VALIDITY).minusSeconds(1);

    assertThat(at(lastMoment).byLink("token").order().id()).isEqualTo(order.getId());
    assertThatThrownBy(() -> at(lastMoment.plusSeconds(1)).byLink("token"))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(OrderErrorCode.ORDER_NOT_FOUND);
    assertThatThrownBy(() -> at(lastMoment).byLink("another"))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(OrderErrorCode.ORDER_NOT_FOUND);
  }

  private GuestOrders at(Instant now) {
    when(history.findByOrderIdOrderByChangedAtAscIdAsc(any(), any())).thenReturn(List.of());
    return new GuestOrders(
        orders, new OrderQueries(orders, history), Clock.fixed(now, ZoneOffset.UTC));
  }

  private static Order guestOrder() {
    Order order =
        Order.place(
            OrderFixtures.guestPickup(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "MS-1"));
    ReflectionTestUtils.setField(order, "id", UUID.randomUUID());
    return order;
  }
}
