package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.loyalty.LoyaltyMembers;
import dev.manish.dishpatch.loyalty.LoyaltyMembers.Standing;
import dev.manish.dishpatch.order.application.Customers.Customer;
import dev.manish.dishpatch.order.application.Customers.CustomerDetail;
import dev.manish.dishpatch.order.application.Customers.CustomerFilter;
import dev.manish.dishpatch.order.application.Customers.CustomerPage;
import dev.manish.dishpatch.order.application.Customers.CustomerSort;
import dev.manish.dishpatch.order.application.Customers.Segment;
import dev.manish.dishpatch.order.domain.OrderingCustomer;
import dev.manish.dishpatch.order.domain.OrderingCustomer.SegmentCounts;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries.BusiestLocation;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries.CustomerSearch;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class CustomersTest {

  private static final CustomerFilter EVERYONE = filter("");
  // Still February in New York.
  private static final Instant NOW = Instant.parse("2027-03-01T03:00:00Z");

  private final UUID location = UUID.randomUUID();
  private final StaffMember owner = StaffMember.owner(UUID.randomUUID());
  private final CustomerQueries queries = mock(CustomerQueries.class);
  private final OrderAnalyticsQueries orders = mock(OrderAnalyticsQueries.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final LoyaltyMembers loyalty = mock(LoyaltyMembers.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final Customers customers =
      new Customers(
          queries,
          mock(OrderRepository.class),
          new ReportRanges(orders, locations, clock),
          locations,
          loyalty,
          events,
          clock);

  @BeforeEach
  void saveLocation() {
    when(orders.locationsWithOrders(any(), any())).thenReturn(List.of(location));
    when(queries.busiest(any())).thenReturn(Optional.of(new BusiestLocation(location, "USD")));
    when(locations.find(location))
        .thenReturn(
            Optional.of(
                new LocationProfile(
                    location,
                    "Main",
                    new LocationProfiles.Address("1 Main St", "", "New York", "NY", "10001", "US"),
                    "+12125550123",
                    ZoneId.of("America/New_York"),
                    Currency.getInstance("USD"),
                    true)));
  }

  @Test
  void theFilters_countFromTheLocationsMonth_andFromToday() {
    CustomerSearch search = searched(filter("  Ana_100%  "));

    assertThat(search.monthStart()).isEqualTo(Instant.parse("2027-02-01T05:00:00Z"));
    assertThat(search.regularSince()).isEqualTo(Instant.parse("2026-08-29T02:00:00Z"));
    assertThat(search.notSeenSince()).isEqualTo(Instant.parse("2026-12-31T03:00:00Z"));
    assertThat(search.pattern()).as("wildcards as themselves").isEqualTo("%ana\\_100\\%%");
    assertThat(search.phonePattern()).isEqualTo("%100%");
  }

  @Test
  void aSearch_looksAtPhones_whenItHasEnoughDigits() {
    assertThat(searched(filter("(212) 555-01")).phonePattern()).isEqualTo("%21255501%");
    assertThat(searched(filter("ana2")).phonePattern()).isEmpty();
  }

  @Test
  void managersSearch_matchesOnlyWholeEmailsAndPhones() {
    StaffMember manager = StaffMember.managerAt(UUID.randomUUID(), Set.of(location));

    CustomerSearch search = searched(manager, filter("Ana_1@Example.com"));
    assertThat(search.pattern()).isEqualTo("%ana\\_1@example.com%");
    assertThat(search.emailPattern()).isEqualTo("ana\\_1@example.com");
    assertThat(searched(manager, filter("555-0187")).phonePattern()).isEmpty();
    assertThat(searched(manager, filter("(212) 555-0187")).phonePattern()).isEqualTo("%2125550187");
    assertThat(searched(owner, filter("ana")).emailPattern()).isEqualTo("%ana%");
  }

  @Test
  void operatorsSearch_matchesWholeContactsOnly_sinceTheirListMasksThem() {
    StaffMember operator = StaffMember.operator(UUID.randomUUID());

    assertThat(searched(operator, filter("ana")).emailPattern()).isEqualTo("ana");
    assertThat(searched(operator, filter("555-0187")).phonePattern()).isEmpty();
  }

  @Test
  void aPage_givesMembersTheirPoints_andGuestsNone() {
    UUID member = UUID.randomUUID();
    UUID account = UUID.randomUUID();
    Standing gold = new Standing(120, Optional.of("Gold"));
    when(queries.page(any(), anyLong(), anyInt()))
        .thenReturn(
            List.of(row(Optional.of(member)), row(Optional.of(account)), row(Optional.empty())));
    when(queries.counts(any())).thenReturn(new SegmentCounts(3, 0, 0, 0, 1));
    when(loyalty.standings(List.of(member, account))).thenReturn(Map.of(member, gold));

    CustomerPage page = customers.page(owner, EVERYONE, 2, 25);

    assertThat(page.customers())
        .extracting(Customer::standing)
        .containsExactly(Optional.of(gold), Optional.empty(), Optional.empty());
    assertThat(page.currency()).contains("USD");
    verify(queries).page(any(), eq(50L), anyInt());
  }

  @Test
  void aManager_getsOnlyTheirLocations() {
    StaffMember nowhere = StaffMember.at(UUID.randomUUID(), Set.of());
    assertThat(customers.page(nowhere, EVERYONE, 0, 25).counts()).isEqualTo(SegmentCounts.NONE);
    verify(queries, never()).busiest(any());

    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));
    CustomerFilter here =
        new CustomerFilter(
            Segment.ALL, Optional.empty(), Optional.of(location), CustomerSort.SPENT);
    assertThatThrownBy(() -> customers.page(elsewhere, here, 0, 25))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationScopeErrorCode.LOCATION_NOT_ASSIGNED));
  }

  @Test
  void oneCustomer_hasAnAverage_andAnUnknownOneIsNotFound() {
    UUID id = UUID.randomUUID();
    when(queries.emailOf(id, List.of(location))).thenReturn(Optional.of("ana@example.com"));
    when(queries.one(any(), any(), any())).thenReturn(Optional.of(row(Optional.empty())));

    CustomerDetail detail = customers.get(owner, id);

    assertThat(detail.averageOrder()).isEqualByComparingTo("6.67");
    assertThatThrownBy(() -> customers.get(owner, UUID.randomUUID()))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
  }

  @Test
  void anExport_isAudited_andReadsPointsInBatches() {
    customers.beginExport(owner, EVERYONE);
    ArgumentCaptor<AuditEvent> audited = ArgumentCaptor.captor();
    verify(events).publishEvent(audited.capture());
    assertThat(audited.getValue().action()).isEqualTo("CUSTOMERS_EXPORTED");

    doAnswer(
            call -> {
              Consumer<OrderingCustomer> rows = call.getArgument(2);
              for (int i = 0; i < 501; i++) {
                rows.accept(row(Optional.empty()));
              }
              return null;
            })
        .when(queries)
        .each(any(), anyInt(), any());
    List<Customer> exported = new ArrayList<>();
    customers.each(owner, EVERYONE, exported::add);

    assertThat(exported).hasSize(501);
    verify(loyalty, times(2)).standings(any());
  }

  private CustomerSearch searched(CustomerFilter filter) {
    return searched(owner, filter);
  }

  private CustomerSearch searched(StaffMember staff, CustomerFilter filter) {
    ArgumentCaptor<CustomerSearch> search = ArgumentCaptor.captor();
    customers.page(staff, filter, 0, 25);
    verify(queries, atLeastOnce()).counts(search.capture());
    return search.getValue();
  }

  private static CustomerFilter filter(String search) {
    return new CustomerFilter(
        Segment.ALL, Optional.of(search), Optional.empty(), CustomerSort.LAST_ORDER);
  }

  private static OrderingCustomer row(Optional<UUID> userId) {
    return new OrderingCustomer(
        UUID.randomUUID(),
        userId,
        TestData.fullName(),
        TestData.email(),
        Optional.empty(),
        3,
        3,
        new BigDecimal("20.00"),
        NOW,
        NOW);
  }
}
