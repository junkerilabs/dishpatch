package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderStream.Interest;
import dev.manish.dishpatch.order.application.OrderStream.Opened;
import dev.manish.dishpatch.order.infrastructure.ChangedOrders;
import dev.manish.dishpatch.order.infrastructure.ChangedOrders.ChangedOrder;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LiveOrdersTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

  private final UUID location = UUID.randomUUID();
  private final StaffMember owner = StaffMember.owner(UUID.randomUUID());
  private final OrderStreams streams = mock(OrderStreams.class);
  private final ChangedOrders changed = mock(ChangedOrders.class);
  private final Locations locations = mock(Locations.class);
  private final OrderStream stream =
      new OrderStream(
          "owner", new Interest(UUID.randomUUID(), location, Optional.empty()), closed -> {});
  private final LiveOrders liveOrders =
      new LiveOrders(
          streams,
          mock(OrderQueries.class),
          mock(GuestOrders.class),
          changed,
          locations,
          new LiveOrderProperties(
              Duration.ofSeconds(20), Duration.ofMinutes(15), Duration.ofMinutes(10), 9, 7, 5),
          Clock.fixed(NOW, ZoneOffset.UTC));

  private TenantContext.Scope tenant;

  @BeforeEach
  void openTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
    given(streams.open(anyString(), anyInt(), any())).willReturn(stream);
    given(locations.isActive(location)).willReturn(true);
  }

  @AfterEach
  void closeTenant() {
    tenant.close();
  }

  @Test
  void firstConnection_missedNothing() {
    Opened opened = liveOrders.atLocation(owner, false, location, Optional.empty());

    assertThat(opened.missed()).isEmpty();
    assertThat(opened.complete()).isTrue();
    verify(changed, never()).atLocation(any(), any(), anyInt());
  }

  @Test
  void pairedScreen_hasItsOwnLimit_andPersonTheirs() {
    StaffMember screen = StaffMember.at(UUID.randomUUID(), Set.of(location));

    liveOrders.atLocation(screen, true, location, Optional.empty());
    liveOrders.atLocation(owner, false, location, Optional.empty());

    verify(streams).open(eq(screen.userId().toString()), eq(5), any());
    verify(streams).open(eq(owner.userId().toString()), eq(7), any());
  }

  @Test
  void laterConnection_isToldWhatChanged_fromMinuteBeforeItsLastEvent() {
    ChangedOrder ready =
        new ChangedOrder(
            UUID.randomUUID(),
            OrderStatus.READY_FOR_PICKUP,
            OrderChannel.WEBSITE,
            NOW.minusSeconds(30),
            true);
    given(changed.atLocation(eq(location), eq(NOW.minusSeconds(120)), anyInt()))
        .willReturn(List.of(ready));

    Opened opened =
        liveOrders.atLocation(owner, false, location, Optional.of(NOW.minusSeconds(60)));

    assertThat(opened.complete()).isTrue();
    assertThat(opened.missed())
        .containsExactly(
            new OrderChange(
                ready.orderId(),
                location,
                OrderChange.Type.MISSED,
                Optional.of(OrderStatus.READY_FOR_PICKUP),
                Optional.of(OrderChannel.WEBSITE),
                Optional.empty(),
                ready.changedAt(),
                true));
  }

  @Test
  void connectionAfterTooLong_orAfterTooManyChanges_hasToReload() {
    Opened late =
        liveOrders.atLocation(
            owner, false, location, Optional.of(NOW.minus(Duration.ofMinutes(11))));
    given(changed.atLocation(any(), any(), anyInt()))
        .willReturn(
            Collections.nCopies(
                LiveOrders.MAX_MISSED + 1,
                new ChangedOrder(
                    UUID.randomUUID(), OrderStatus.PENDING, OrderChannel.WEBSITE, NOW, false)));
    Opened busy = liveOrders.atLocation(owner, false, location, Optional.of(NOW));

    assertThat(List.of(late, busy))
        .allSatisfy(opened -> {
          assertThat(opened.complete()).isFalse();
          assertThat(opened.missed()).isEmpty();
          assertThat(opened.stream().isClosed()).isFalse();
        });
  }

  @Test
  void failedCatchUp_leavesNoOpenStream() {
    given(changed.atLocation(any(), any(), anyInt())).willThrow(new IllegalStateException("down"));

    assertThatThrownBy(() -> liveOrders.atLocation(owner, false, location, Optional.of(NOW)))
        .isInstanceOf(IllegalStateException.class);
    assertThat(stream.isClosed()).isTrue();
  }

  @Test
  void otherLocations_openNothing() {
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));
    UUID unknown = UUID.randomUUID();

    assertRefused(LocationScopeErrorCode.LOCATION_NOT_ASSIGNED, elsewhere, location);
    assertRefused(PlatformErrorCode.NOT_FOUND, owner, unknown);
    verify(streams, never()).open(anyString(), anyInt(), any());
  }

  private void assertRefused(
      dev.manish.dishpatch.shared.error.ErrorCode code, StaffMember staff, UUID locationId) {
    assertThatThrownBy(() -> liveOrders.atLocation(staff, false, locationId, Optional.empty()))
        .isInstanceOfSatisfying(
            DomainException.class, refused -> assertThat(refused.code()).isEqualTo(code));
  }
}
