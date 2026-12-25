package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.ArchivedLocations;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class LocationGeocodingTest {

  private static final PostalAddress ADDRESS =
      new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US");

  private final LocationRepository repository = mock(LocationRepository.class);
  private final LocationManagement locations =
      new LocationManagement(
          repository,
          mock(SpecialHoursRepository.class),
          mock(ArchivedLocations.class),
          mock(ApplicationEventPublisher.class),
          Clock.systemUTC());

  @Test
  void browserKey_blankOrMissing_isNone() {
    UUID id = givenLocation();

    assertThat(geocoding(" ").browserKey(id)).isEmpty();
    assertThat(geocoding(null).browserKey(id)).isEmpty();
    assertThat(geocoding("browser").browserKey(id)).contains("browser");
  }

  @Test
  void placeAt_afterTheAddressChanged_isStale() {
    UUID id = givenLocation();
    PostalAddress before = new PostalAddress("9 Old Rd", null, "New York", "NY", "10001", "US");

    assertThatThrownBy(() -> locations.placeAt(id, before, new Coordinates(1, 2)))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.STALE_VERSION));
  }

  private LocationGeocoding geocoding(String browserKey) {
    return new LocationGeocoding(
        locations,
        mock(Geocoder.class),
        new MapsProperties(null, browserKey, Duration.ofDays(30), 1000, 10000, 100));
  }

  private UUID givenLocation() {
    UUID id = UUID.randomUUID();
    Location location =
        new Location(
            "main",
            "Main",
            ADDRESS,
            "+12125550123",
            ZoneId.of("America/New_York"),
            Currency.getInstance("USD"),
            "MS-");
    given(repository.findById(any())).willReturn(Optional.of(location));
    return id;
  }
}
