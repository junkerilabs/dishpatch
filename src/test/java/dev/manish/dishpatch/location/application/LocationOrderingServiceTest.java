package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.location.infrastructure.CateringSettingsRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LocationOrderingServiceTest {

  @Test
  void status_otherFailure_isNotTakenForMissingLocation() {
    PublicLocationCache cache = mock(PublicLocationCache.class);
    UUID id = UUID.randomUUID();
    DomainException failure =
        new DomainException(PlatformErrorCode.SERVICE_UNAVAILABLE, "Database unavailable");
    given(cache.get(id)).willThrow(failure);
    LocationOrderingService service =
        new LocationOrderingService(
            cache,
            mock(DeliveryZones.class),
            mock(LocationRepository.class),
            mock(CateringSchedule.class),
            mock(CateringSettingsRepository.class),
            mock(AcceptedPayments.class));

    assertThatThrownBy(() -> service.status(id, Instant.now())).isSameAs(failure);
  }
}
