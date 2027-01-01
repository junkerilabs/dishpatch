package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.DeliveryZoneMatches;
import dev.manish.dishpatch.location.infrastructure.DeliveryZoneRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionOperations;

/** What a delivery that staff make anyway costs (KAN-488). */
class DeliveryZonesTest {

  private static final UUID LOCATION = UUID.randomUUID();
  private static final PostalAddress HOME =
      new PostalAddress("12 Main St", null, "New York", "NY", "10001", "US");

  private final LocationRepository locations = mock(LocationRepository.class);
  private final DeliveryZoneMatches matches = mock(DeliveryZoneMatches.class);
  private final Geocoder geocoder = mock(Geocoder.class);
  private final DeliveryZones zones =
      new DeliveryZones(
          mock(DeliveryZoneRepository.class),
          matches,
          locations,
          geocoder,
          mock(ApplicationEventPublisher.class),
          TransactionOperations.withoutTransaction());

  @Test
  void addressOutsideEveryZone_costsTheLocationsOwnFee() {
    location(true);
    when(geocoder.locate(anyString())).thenReturn(Optional.of(new Coordinates(40.7, -74.0)));
    when(matches.covering(any(), any())).thenReturn(List.of());

    assertThat(zones.quote(LOCATION, HOME).deliverable()).isFalse();
    assertStandard(zones.quoteAnyway(LOCATION, HOME));
  }

  @Test
  void addressNobodyCanLookUp_costsTheLocationsOwnFee() {
    location(true);
    when(geocoder.locate(anyString()))
        .thenReturn(Optional.empty())
        .thenThrow(new DomainException(LocationErrorCode.MAPS_UNAVAILABLE, "down"));

    assertStandard(zones.quoteAnyway(LOCATION, HOME));
    assertStandard(zones.quoteAnyway(LOCATION, HOME));
  }

  @Test
  void locationThatDeliversNothing_orIsUnknown_refusesAnyway() {
    location(false);
    assertThat(zones.quoteAnyway(LOCATION, HOME).reason())
        .isEqualTo(DeliveryQuote.Reason.DELIVERY_NOT_OFFERED);

    when(locations.findById(LOCATION)).thenReturn(Optional.empty());
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> zones.quoteAnyway(LOCATION, HOME))
        .extracting(DomainException::code)
        .isEqualTo(PlatformErrorCode.NOT_FOUND);
  }

  private static void assertStandard(DeliveryQuote quote) {
    assertThat(quote.deliverable()).isTrue();
    assertThat(quote.zones())
        .singleElement()
        .satisfies(terms -> {
          assertThat(terms.zoneId()).isNull();
          assertThat(terms.deliveryFee()).isEqualTo(usd("4.00"));
          assertThat(terms.minOrderAmount()).isEqualTo(usd("15.00"));
        });
  }

  private void location(boolean delivers) {
    Location location =
        new Location(
            "main",
            "Main",
            HOME,
            "+12125550123",
            ZoneId.of("America/New_York"),
            Currency.getInstance("USD"),
            "M-");
    BigDecimal zero = new BigDecimal("0.00");
    location.changeOrderingRules(
        new OrderingRules(
            zero,
            zero,
            new BigDecimal("4.00"),
            new BigDecimal("10.00"),
            null,
            new BigDecimal("15.00"),
            30,
            null,
            null,
            30,
            true,
            delivers));
    when(locations.findById(LOCATION)).thenReturn(Optional.of(location));
  }

  private static Money usd(String amount) {
    return new Money(new BigDecimal(amount), Currency.getInstance("USD"));
  }
}
