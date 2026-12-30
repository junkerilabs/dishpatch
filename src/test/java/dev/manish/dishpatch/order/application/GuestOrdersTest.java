package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.order.OrderDeliveries;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderTenders;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.domain.GuestOrderLink;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries;
import dev.manish.dishpatch.order.infrastructure.GuestOrderLinkRepository;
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
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class GuestOrdersTest {

  private final OrderRepository orders = mock(OrderRepository.class);
  private final GuestOrderLinkRepository links = mock(GuestOrderLinkRepository.class);
  private final OrderStatusChangeRepository history = mock(OrderStatusChangeRepository.class);

  @Test
  void issueLink_savesOnlyTheTokensHash_inNewLink_withoutSavingTheOrder() {
    UUID order = UUID.randomUUID();
    when(orders.existsByIdAndCustomerIdIsNull(order)).thenReturn(true);
    ArgumentCaptor<GuestOrderLink> saved = ArgumentCaptor.forClass(GuestOrderLink.class);

    String token = at(OrderFixtures.PLACED_AT).issueLink(order);

    assertThat(token).hasSize(43);
    verify(links).save(saved.capture());
    assertThat(saved.getValue().getOrderId()).isEqualTo(order);
    assertThat(saved.getValue()).extracting("tokenHash").isEqualTo(OpaqueTokens.hash(token));
    verify(orders, never()).saveAndFlush(any());
  }

  @Test
  void issueLink_eachTimeGivesFreshToken_andKeepsTheEarlierLinks() {
    UUID order = UUID.randomUUID();
    when(orders.existsByIdAndCustomerIdIsNull(order)).thenReturn(true);
    GuestOrders guests = at(OrderFixtures.PLACED_AT);

    String first = guests.issueLink(order);
    String second = guests.issueLink(order);

    assertThat(second).isNotEqualTo(first);
    verify(links, times(2)).save(any());
  }

  @Test
  void issueLink_forSignedInCustomersOrder_isRefused() {
    // No guest order has the id, yet the order exists: a signed-in customer placed it.
    Order customers = guestOrder();
    when(orders.existsByIdAndCustomerIdIsNull(customers.getId())).thenReturn(false);
    when(orders.findById(customers.getId())).thenReturn(Optional.of(customers));

    assertThatThrownBy(() -> at(OrderFixtures.PLACED_AT).issueLink(customers.getId()))
        .isInstanceOf(IllegalStateException.class);
    verify(links, never()).save(any());
  }

  @Test
  void issueLink_forMissingOrder_isNotFound() {
    UUID missing = UUID.randomUUID();
    when(orders.existsByIdAndCustomerIdIsNull(missing)).thenReturn(false);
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
    when(links.findByTokenHash(OpaqueTokens.hash("token")))
        .thenReturn(Optional.of(GuestOrderLink.of(order.getId(), OpaqueTokens.hash("token"))));
    when(orders.findById(order.getId())).thenReturn(Optional.of(order));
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

  @Test
  void orderFor_answersTheLinksOrder_untilTheLinkRunsOut() {
    Order order = guestOrder();
    when(links.findByTokenHash(OpaqueTokens.hash("token")))
        .thenReturn(Optional.of(GuestOrderLink.of(order.getId(), OpaqueTokens.hash("token"))));
    when(orders.findById(order.getId())).thenReturn(Optional.of(order));
    Instant lastMoment = OrderFixtures.PLACED_AT.plus(GuestOrders.LINK_VALIDITY).minusSeconds(1);

    assertThat(at(lastMoment).orderFor("token")).contains(order.getId());
    assertThat(at(lastMoment.plusSeconds(1)).orderFor("token")).isEmpty();
    assertThat(at(lastMoment).orderFor("another")).isEmpty();
  }

  private GuestOrders at(Instant now) {
    when(history.findByOrderIdOrderByChangedAtAscIdAsc(any(), any())).thenReturn(List.of());
    return new GuestOrders(
        orders,
        links,
        new OrderQueries(
            orders,
            history,
            mock(OrderDeliveries.class),
            mock(OrderTenders.class),
            mock(CustomerContacts.class),
            mock(CustomerQueries.class)),
        Clock.fixed(now, ZoneOffset.UTC));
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
