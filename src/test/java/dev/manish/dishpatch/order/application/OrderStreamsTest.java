package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderStream.Interest;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.LiveUpdatesListener;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class OrderStreamsTest {

  private static final Duration SOON = Duration.ofMillis(200);

  /** The most streams one holder has open. */
  private static final int LIMIT = 2;

  private final UUID tenant = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final UUID order = UUID.randomUUID();
  private final LiveUpdatesListener listener = mock(LiveUpdatesListener.class);
  private final JsonMapper json = JsonMapper.builder().build();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final OrderStreams streams =
      new OrderStreams(
          listener,
          new LiveOrderProperties(
              Duration.ofSeconds(20), Duration.ofMinutes(15), Duration.ofMinutes(10), 3, 1, 1),
          json,
          meters);

  @BeforeEach
  void listening() {
    given(listener.listen(eq(streams), any())).willReturn(true);
    streams.start();
  }

  @Test
  void received_change_reachesOnlyTheStreamsThatCoverIt() throws InterruptedException {
    OrderChange change = change(order, location);
    final OrderStream feed = streams.open("staff", LIMIT, location());
    final OrderStream thisOrder =
        streams.open("customer", LIMIT, new Interest(tenant, location, orderId(order)));
    final OrderStream otherOrder =
        streams.open(
            "neighbour", LIMIT, new Interest(tenant, location, orderId(UUID.randomUUID())));

    streams.received(message(tenant, change));

    assertThat(otherOrder.next(SOON)).isEmpty();
    assertThat(feed.next(SOON)).contains(change);
    assertThat(thisOrder.next(SOON)).contains(change);
  }

  @Test
  void received_call_reachesTheLocationsScreens_andNobodyWhoFollowsAnOrder()
      throws InterruptedException {
    CallChange call = new CallChange(UUID.randomUUID(), location, true, Instant.now());
    final OrderStream feed = streams.open("staff", LIMIT, location());
    final OrderStream customer =
        streams.open("customer", LIMIT, new Interest(tenant, location, orderId(order)));

    streams.received(json.writeValueAsString(OrderChangeMessage.about(tenant, call)));

    assertThat(feed.next(SOON)).contains(call);
    assertThat(customer.next(SOON)).isEmpty();
  }

  @Test
  void received_changeOfAnotherRestaurantOrLocation_isNotPassedOn() throws InterruptedException {
    OrderStream feed = streams.open("staff", LIMIT, location());

    streams.received(message(UUID.randomUUID(), change(order, location)));
    streams.received(message(tenant, change(order, UUID.randomUUID())));

    assertThat(feed.next(SOON)).isEmpty();
    assertThat(feed.isClosed()).isFalse();
  }

  @Test
  void received_messageOfNewerVersion_isReadWithoutItsNewFields_andAnUnreadableOneIsSkipped()
      throws InterruptedException {
    OrderStream feed = streams.open("staff", LIMIT, location());
    OrderChange change = change(order, location);

    streams.received("not json");
    streams.received(message(tenant, change).replaceFirst("\\{", "{\"added\":1,"));

    assertThat(feed.next(SOON)).contains(change);
  }

  @Test
  void open_beyondWhatOneHolderMayHave_isRefusedUntilOneCloses() {
    OrderStream first = streams.open("staff", LIMIT, location());
    streams.open("staff", LIMIT, location());

    assertThatThrownBy(() -> streams.open("staff", LIMIT, location()))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused -> assertThat(refused.code()).isEqualTo(OrderErrorCode.TOO_MANY_LIVE_STREAMS));

    first.close();
    assertThat(meters.get("dishpatch.orders.live.streams").gauge().value()).isEqualTo(1);
    assertThat(streams.open("staff", LIMIT, location()).isClosed()).isFalse();
  }

  @Test
  void open_onFullInstance_isUnavailable() {
    streams.open("one", LIMIT, location());
    streams.open("two", LIMIT, location());
    streams.open("three", LIMIT, location());

    assertUnavailable("four");
  }

  @Test
  void open_withoutTheDatabaseConnection_isUnavailable() {
    given(listener.listen(eq(streams), any())).willReturn(false);

    assertUnavailable("staff");
  }

  @Test
  void open_whenTheConnectionBreaksMeanwhile_isUnavailable_andLeavesNoStream() {
    given(listener.listen(eq(streams), any())).willReturn(true, false);
    assertUnavailable("staff");

    given(listener.listen(eq(streams), any())).willReturn(true);
    streams.open("staff", LIMIT, location());
    assertThat(streams.open("staff", LIMIT, location()).isClosed()).isFalse();
  }

  @Test
  void interrupted_closesEveryStream_soClientsCatchUp() throws InterruptedException {
    OrderStream feed = streams.open("staff", LIMIT, location());

    streams.interrupted();

    assertThat(feed.next(Duration.ofMinutes(1))).isEmpty();
    assertThat(feed.isClosed()).isTrue();
  }

  @Test
  void stop_closesEveryStream_andOpensNoMore() {
    OrderStream feed = streams.open("staff", LIMIT, location());

    streams.stop();

    assertThat(streams.isRunning()).isFalse();
    assertThat(feed.isClosed()).isTrue();
    assertUnavailable("staff");
  }

  @Test
  void slowStream_isClosedInsteadOfHoldingChangesWithoutEnd() {
    OrderStream feed = streams.open("staff", LIMIT, location());

    for (int i = 0; i <= OrderStream.MAX_WAITING; i++) {
      streams.received(message(tenant, change(order, location)));
    }

    assertThat(feed.isClosed()).isTrue();
  }

  private void assertUnavailable(String holder) {
    assertThatThrownBy(() -> streams.open(holder, LIMIT, location()))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused ->
                assertThat(refused.code()).isEqualTo(OrderErrorCode.LIVE_UPDATES_UNAVAILABLE));
  }

  private Interest location() {
    return new Interest(tenant, location, Optional.empty());
  }

  private static Optional<UUID> orderId(UUID id) {
    return Optional.of(id);
  }

  private static OrderChange change(UUID order, UUID location) {
    return new OrderChange(
        order,
        location,
        OrderChange.Type.STATUS,
        Optional.of(OrderStatus.PREPARING),
        Optional.empty(),
        Optional.empty(),
        Instant.parse("2027-03-15T12:00:00.123456Z"));
  }

  private String message(UUID tenantId, OrderChange change) {
    return json.writeValueAsString(OrderChangeMessage.about(tenantId, change));
  }
}
