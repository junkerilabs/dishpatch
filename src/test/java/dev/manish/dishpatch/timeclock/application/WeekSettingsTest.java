package dev.manish.dishpatch.timeclock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import dev.manish.dishpatch.timeclock.infrastructure.TimeClockSettingsRepository;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class WeekSettingsTest {

  @Test
  void change_isRefused_forManagers() {
    UUID location = UUID.randomUUID();
    LocationProfiles locations = mock(LocationProfiles.class);
    when(locations.find(location)).thenReturn(Optional.of(mock(LocationProfile.class)));
    TimeClockSettingsRepository stored = mock(TimeClockSettingsRepository.class);
    WeekSettings settings =
        new WeekSettings(stored, locations, mock(ApplicationEventPublisher.class));
    StaffMember manager = StaffMember.managerAt(UUID.randomUUID(), Set.of(location));

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(
            () -> settings.change(manager, location, IfMatch.require("\"0\""), WeekRules.DEFAULT))
        .satisfies(
            refused -> assertThat(refused.code()).isEqualTo(LocationScopeErrorCode.OWNERS_ONLY));
    verify(stored, never()).saveAndFlush(any());
  }
}
