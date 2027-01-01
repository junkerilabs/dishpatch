package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.order.OrderDeliveries;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderTenders;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.application.OrderQueries.Contact;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderQueries.Filter;
import dev.manish.dishpatch.order.application.OrderQueries.OrderPage;
import dev.manish.dishpatch.order.application.OrderQueries.Position;
import dev.manish.dishpatch.order.application.OrderQueries.Summary;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderSearch;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;

class OrderQueriesTest {

  private static final Filter NONE =
      new Filter(
          Optional.empty(),
          Set.of(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          false,
          Optional.empty());

  private static final CustomerContacts.Person BO =
      new CustomerContacts.Person("Bo", Optional.of(TestData.email()), Optional.empty());

  private final UUID location = UUID.randomUUID();
  private final UUID customer = UUID.randomUUID();
  private final OrderRepository orders = mock(OrderRepository.class);
  private final OrderStatusChangeRepository history = mock(OrderStatusChangeRepository.class);
  private final OrderDeliveries deliveries = mock(OrderDeliveries.class);
  private final OrderTenders tenders = mock(OrderTenders.class);
  private final CustomerContacts customers = mock(CustomerContacts.class);
  private final CustomerQueries people = mock(CustomerQueries.class);
  private final OrderQueries queries =
      new OrderQueries(orders, history, deliveries, tenders, customers, people);

  @Test
  void customers_seeOnlyTheirOwnOrders_atAnyLocation() {
    queries.list(new OrderViewer.Customer(customer), NONE, Optional.empty(), 20);

    OrderSearch search = searched(21);
    assertThat(search.everyLocation()).isTrue();
    assertThat(search.customerId()).isEqualTo(customer);
    assertThat(search.afterPlacedAt()).isNull();
  }

  @Test
  void staff_seeTheirLocations_withTheFiltersAndCursorTheyGave() {
    Instant from = Instant.parse("2027-03-01T00:00:00Z");
    Instant to = Instant.parse("2027-03-02T00:00:00Z");
    Position after = new Position(Instant.parse("2027-03-01T12:00:00Z"), UUID.randomUUID());
    Filter filter =
        new Filter(
            Optional.of(location),
            Set.of(OrderStatus.CONFIRMED, OrderStatus.PREPARING),
            Optional.of(Fulfillment.DELIVERY),
            Optional.empty(),
            Optional.of(from),
            Optional.of(to),
            Optional.of("MS-9"),
            false,
            Optional.empty());

    queries.list(staffAt(location), filter, Optional.of(after), 5);

    OrderSearch search = searched(6);
    assertThat(search.everyLocation()).isFalse();
    assertThat(search.locationIds()).containsExactly(location);
    assertThat(search.customerId()).isNull();
    assertThat(search.locationId()).isEqualTo(location);
    assertThat(search.statuses())
        .containsExactlyInAnyOrder(OrderStatus.CONFIRMED, OrderStatus.PREPARING);
    assertThat(search.fulfillment()).isEqualTo(Fulfillment.DELIVERY);
    assertThat(search.placedFrom()).isEqualTo(from);
    assertThat(search.placedTo()).isEqualTo(to);
    assertThat(search.orderNumber()).isEqualTo("MS-9");
    assertThat(search.afterPlacedAt()).isEqualTo(after.at());
    assertThat(search.afterId()).isEqualTo(after.id());
  }

  @Test
  void staffWithNoLocations_matchNothing_andOwnersSeeEveryLocation() {
    queries.list(
        new OrderViewer.Staff(StaffMember.at(UUID.randomUUID(), Set.of())),
        NONE,
        Optional.empty(),
        20);
    assertThat(searched(21).locationIds()).containsExactly(new UUID(0, 0));

    queries.list(
        new OrderViewer.Staff(StaffMember.owner(UUID.randomUUID())), NONE, Optional.empty(), 20);
    ArgumentCaptor<OrderSearch> search = ArgumentCaptor.forClass(OrderSearch.class);
    verify(orders, times(2)).search(search.capture(), eq(Limit.of(21)));
    assertThat(search.getValue().everyLocation()).isTrue();
  }

  @Test
  void staffFilteringByAnotherLocation_areRefused() {
    Filter elsewhere =
        new Filter(
            Optional.of(UUID.randomUUID()),
            Set.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            false,
            Optional.empty());

    assertThatThrownBy(() -> queries.list(staffAt(location), elsewhere, Optional.empty(), 20))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationScopeErrorCode.LOCATION_NOT_ASSIGNED));
  }

  @Test
  void search_findsSignedInCustomersToo_andPartsOfContactsForOwnersOnly() {
    when(people.accounts("%ana%", "%ana%", OrderQueries.MAX_ACCOUNTS))
        .thenReturn(List.of(customer));

    queries.list(
        new OrderViewer.Staff(StaffMember.owner(UUID.randomUUID())),
        typed(" Ana "),
        Optional.empty(),
        20);
    OrderSearch.Text byOwner = searched(21).text();
    assertThat(byOwner.pattern()).isEqualTo("%ana%");
    assertThat(byOwner.emailPattern()).isEqualTo("%ana%");
    assertThat(byOwner.customerIds()).containsExactly(customer);

    queries.list(staffAt(location), typed("Ana"), Optional.empty(), 5);
    OrderSearch.Text byStaff = searched(6).text();
    assertThat(byStaff.pattern()).isEqualTo("%ana%");
    assertThat(byStaff.emailPattern()).isEqualTo("ana");

    queries.list(staffAt(location), typed("  "), Optional.empty(), 7);
    assertThat(searched(8).text()).isNull();
  }

  @Test
  void counts_haveEveryStatus_zeroIncluded() {
    when(orders.countByStatus(any())).thenReturn(Map.of(OrderStatus.READY, 2L));

    Map<OrderStatus, Long> counts = queries.countByStatus(staffAt(location), NONE);

    assertThat(counts)
        .containsOnlyKeys(OrderStatus.values())
        .containsEntry(OrderStatus.READY, 2L)
        .containsEntry(OrderStatus.PENDING, 0L);
  }

  private static Filter typed(String search) {
    return new Filter(
        Optional.empty(),
        Set.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        false,
        Optional.of(search));
  }

  @Test
  void aFullPage_saysWhereTheNextStarts_andTheLastPageDoesNot() {
    Order newest = saved(customerOrder());
    Order older = saved(customerOrder());
    when(orders.search(any(), eq(Limit.of(2)))).thenReturn(List.of(newest, older));
    when(orders.search(any(), eq(Limit.of(3)))).thenReturn(List.of(newest, older));

    OrderPage full = queries.list(new OrderViewer.Customer(customer), NONE, Optional.empty(), 1);
    OrderPage last = queries.list(new OrderViewer.Customer(customer), NONE, Optional.empty(), 2);

    assertThat(full.orders())
        .singleElement()
        .satisfies(summary -> {
          assertThat(summary.id()).isEqualTo(newest.getId());
          assertThat(summary.payment()).isEqualTo(OrderView.Payment.AWAITING_CARD_PAYMENT);
          assertThat(summary.total()).isEqualTo(Money.of("2.50", "USD"));
          assertThat(summary.guestName()).isEmpty();
        });
    assertThat(full.next()).contains(new Position(newest.getPlacedAt(), newest.getId()));
    assertThat(last.orders()).hasSize(2);
    assertThat(last.next()).isEmpty();
  }

  @Test
  void detail_showsTheOrderAndItsHistory_toThoseWhoMaySeeIt() {
    Order order = saved(customerOrder());
    when(orders.findById(order.getId())).thenReturn(Optional.of(order));
    when(history.findByOrderIdOrderByChangedAtDescIdDesc(
            order.getId(), Limit.of(OrderQueries.MAX_HISTORY)))
        .thenReturn(
            List.of(
                OrderStatusChange.bySystem(
                    order.getId(),
                    OrderStatus.PENDING,
                    OrderStatus.CANCELLED,
                    "Payment never arrived",
                    order.getPlacedAt().plusSeconds(60)),
                OrderStatusChange.placed(order.getId(), order.getPlacedAt())));

    OrderQueries.Detail detail = queries.detail(new OrderViewer.Customer(customer), order.getId());

    assertThat(detail.order().id()).isEqualTo(order.getId());
    assertThat(detail.order().fulfillment()).isEqualTo(Fulfillment.PICKUP);
    assertThat(detail.history())
        .extracting(OrderQueries.StatusChange::to)
        .containsExactly(OrderStatus.PENDING, OrderStatus.CANCELLED);
    assertThat(detail.history().getFirst().from()).isEmpty();
    assertThat(queries.detail(staffAt(location), order.getId()).order().id())
        .isEqualTo(order.getId());
    assertNotFound(new OrderViewer.Customer(UUID.randomUUID()), order.getId());
    assertNotFound(staffAt(UUID.randomUUID()), order.getId());
    assertNotFound(new OrderViewer.Customer(customer), UUID.randomUUID());
  }

  @Test
  void guestOrders_areNoCustomersOwn() {
    Order guest =
        saved(
            Order.place(
                OrderFixtures.guestPickup(
                    location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-3")));
    when(orders.findById(guest.getId())).thenReturn(Optional.of(guest));

    assertNotFound(new OrderViewer.Customer(customer), guest.getId());
  }

  @Test
  void lists_showEachOrdersItemsAndNotes() {
    Order guest =
        saved(
            Order.place(
                OrderFixtures.scheduled(
                    OrderFixtures.guestPickup(
                        location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-4"),
                    OrderFixtures.PLACED_AT.plus(Duration.ofDays(2)),
                    OrderFixtures.PLACED_AT.plus(Duration.ofDays(1)))));
    when(orders.findUpcoming(anyBoolean(), any(), any(), any(), any())).thenReturn(List.of(guest));
    when(orders.search(any(), any())).thenReturn(List.of(guest));
    StaffMember staff = StaffMember.at(UUID.randomUUID(), Set.of(location));

    assertThat(queries.upcoming(staff, Optional.empty(), Optional.empty(), 20).orders())
        .extracting(OrderQueries.Summary::guestName)
        .containsExactly(Optional.of("Ana"));
    assertThat(queries.list(new OrderViewer.Staff(staff), NONE, Optional.empty(), 20).orders())
        .singleElement()
        .satisfies(row -> {
          assertThat(row.lines()).isEqualTo(OrderViews.view(guest).lines()).hasSize(2);
          assertThat(row.lines().getFirst().specialInstructions()).isEqualTo("<no onions>");
          assertThat(row.lines().getFirst().modifiers())
              .extracting(OrderView.Modifier::choiceName)
              .containsExactly("Cheese");
          assertThat(row.specialInstructions()).isEqualTo("Ring the bell");
        });
  }

  @Test
  void staff_seeWhoEachOrderIsFor_withOneLookupForThePage() {
    Order first = saved(customerOrder());
    Order second = saved(customerOrder());
    Order guests = saved(guestOrder());
    when(orders.search(any(), any())).thenReturn(List.of(first, guests, second));
    when(orders.findUpcoming(anyBoolean(), any(), any(), any(), any()))
        .thenReturn(List.of(saved(scheduled(customerOrderToPlace()))));
    when(customers.people(Set.of(customer))).thenReturn(Map.of(customer, BO));

    List<Summary> page = queries.list(staffAt(location), NONE, Optional.empty(), 20).orders();

    assertThat(page)
        .extracting(Summary::customerName)
        .containsExactly(Optional.of("Bo"), Optional.of("Ana"), Optional.of("Bo"));
    assertThat(page)
        .extracting(Summary::guestName)
        .containsExactly(Optional.empty(), Optional.of("Ana"), Optional.empty());
    verify(customers).people(any());
    assertThat(
            queries
                .upcoming(
                    StaffMember.at(UUID.randomUUID(), Set.of(location)),
                    Optional.empty(),
                    Optional.empty(),
                    20)
                .orders())
        .extracting(Summary::customerName)
        .containsExactly(Optional.of("Bo"));
    assertThat(page.toString()).doesNotContain("Bo", "Ana");
  }

  @Test
  void staff_seeHowToReachWhoeverOrdered() {
    Order signedIn = saved(customerOrder());
    Order guests = saved(guestOrder());
    when(orders.findById(signedIn.getId())).thenReturn(Optional.of(signedIn));
    when(orders.findById(guests.getId())).thenReturn(Optional.of(guests));
    when(customers.people(Set.of(customer))).thenReturn(Map.of(customer, BO));

    Detail theirs = queries.detail(staffAt(location), signedIn.getId());

    assertThat(theirs.contact())
        .contains(new Contact(Optional.of("Bo"), BO.email(), Optional.empty()));
    assertThat(theirs.toString()).doesNotContain("Bo", BO.email().orElseThrow());
    assertThat(theirs.contact().toString()).doesNotContain("Bo", BO.email().orElseThrow());
    assertThat(queries.detail(staffAt(location), guests.getId()).contact())
        .contains(new Contact("Ana", OrderFixtures.GUEST_EMAIL, "+12125550123"));
  }

  /** Someone whose order staff took may have given a phone number only, or nothing (KAN-367). */
  @Test
  void staff_seeWhatWalkInGave() {
    Order caller =
        saved(
            fromTill(
                new OrderCustomer.WalkIn(
                    Optional.empty(), Optional.empty(), Optional.of("+12125550187"))));
    Order nobody =
        saved(
            fromTill(
                new OrderCustomer.WalkIn(Optional.empty(), Optional.empty(), Optional.empty())));
    when(orders.findById(caller.getId())).thenReturn(Optional.of(caller));
    when(orders.findById(nobody.getId())).thenReturn(Optional.of(nobody));

    assertThat(queries.detail(staffAt(location), caller.getId()).contact())
        .contains(new Contact(Optional.empty(), Optional.empty(), Optional.of("+12125550187")));
    assertThat(queries.detail(staffAt(location), nobody.getId()).contact()).isEmpty();
  }

  @Test
  void customersAndGuests_getNoContact_andNobodyIsLookedUpForThem() {
    Order order = saved(customerOrder());
    when(orders.findById(order.getId())).thenReturn(Optional.of(order));
    when(orders.search(any(), any())).thenReturn(List.of(order));
    OrderViewer viewer = new OrderViewer.Customer(customer);

    assertThat(queries.detail(viewer, order.getId()).contact()).isEmpty();
    assertThat(queries.detailOf(saved(guestOrder())).contact()).isEmpty();
    assertThat(queries.list(viewer, NONE, Optional.empty(), 20).orders())
        .extracting(Summary::customerName)
        .containsExactly(Optional.empty());
    verifyNoInteractions(customers);
  }

  @Test
  void deletedCustomers_leaveNoContact_onTheirOrdersOrTheirGuestOrders() {
    Order signedIn = saved(customerOrder());
    Order guests = saved(guestOrder());
    ReflectionTestUtils.setField(guests, "guestName", CustomerIdentity.ERASED_NAME);
    ReflectionTestUtils.setField(guests, "guestPhone", CustomerIdentity.ERASED_PHONE);
    when(orders.search(any(), any())).thenReturn(List.of(signedIn, guests));
    when(orders.findById(guests.getId())).thenReturn(Optional.of(guests));

    assertThat(queries.list(staffAt(location), NONE, Optional.empty(), 20).orders())
        .extracting(Summary::customerName)
        .containsExactly(Optional.empty(), Optional.empty());
    assertThat(queries.detail(staffAt(location), guests.getId()).contact()).isEmpty();
  }

  private void assertNotFound(OrderViewer viewer, UUID orderId) {
    assertThatThrownBy(() -> queries.detail(viewer, orderId))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
  }

  private OrderSearch searched(int limit) {
    ArgumentCaptor<OrderSearch> search = ArgumentCaptor.forClass(OrderSearch.class);
    verify(orders).search(search.capture(), eq(Limit.of(limit)));
    return search.getValue();
  }

  private static OrderViewer staffAt(UUID locationId) {
    return new OrderViewer.Staff(StaffMember.at(UUID.randomUUID(), Set.of(locationId)));
  }

  private Order customerOrder() {
    return Order.place(customerOrderToPlace());
  }

  private NewOrder customerOrderToPlace() {
    return OrderFixtures.customerPickupPaidOnline(location, customer, UUID.randomUUID(), "MS-1");
  }

  private Order guestOrder() {
    return Order.place(
        OrderFixtures.guestPickup(
            location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-5"));
  }

  private Order fromTill(OrderCustomer.WalkIn guest) {
    return Order.place(
        OrderFixtures.from(
            customerOrderToPlace(), guest, OrderSource.till(UUID.randomUUID(), Optional.empty())));
  }

  private static Order scheduled(NewOrder order) {
    return Order.place(
        OrderFixtures.scheduled(
            order,
            OrderFixtures.PLACED_AT.plus(Duration.ofDays(2)),
            OrderFixtures.PLACED_AT.plus(Duration.ofDays(1))));
  }

  private static Order saved(Order order) {
    ReflectionTestUtils.setField(order, "id", UUID.randomUUID());
    return order;
  }
}
