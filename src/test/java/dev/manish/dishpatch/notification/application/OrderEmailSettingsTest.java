package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.domain.CustomerEmailPreference;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.notification.infrastructure.CustomerEmailPreferenceRepository;
import dev.manish.dishpatch.notification.infrastructure.LocationEmailSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestData;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

class OrderEmailSettingsTest {

  private static final Choice QUIET = new Choice(false, false, false, Optional.empty());

  private final UUID location = UUID.randomUUID();
  private final LocationEmailSettingsRepository locationSettings =
      mock(LocationEmailSettingsRepository.class);
  private final CustomerEmailPreferenceRepository preferences =
      mock(CustomerEmailPreferenceRepository.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final CustomerContacts customers = mock(CustomerContacts.class);
  private final OfferConsents offers = mock(OfferConsents.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final OrderEmailSettings settings =
      new OrderEmailSettings(locationSettings, preferences, locations, customers, offers, events);

  @Test
  void locationWithoutSettings_readsTheDefaultsAsVersionZero_andItsFirstChangeIsSaved() {
    final StaffMember owner = StaffMember.owner(UUID.randomUUID());
    when(locations.find(location)).thenReturn(Optional.of(mock(LocationProfile.class)));
    when(locationSettings.findByLocationId(location)).thenReturn(Optional.empty());
    when(locationSettings.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

    assertThat(settings.forStaff(owner, location))
        .isEqualTo(new OrderEmailSettings.Versioned(Choice.DEFAULT, 0));
    assertThat(settings.forLocation(location)).isEqualTo(Choice.DEFAULT);
    assertThat(settings.change(owner, location, ifMatch(0), QUIET))
        .isEqualTo(new OrderEmailSettings.Versioned(QUIET, 1));
    verify(events)
        .publishEvent(
            new AuditEvent(
                "ORDER_EMAIL_SETTINGS_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                owner.userId(),
                "location",
                location.toString()));
  }

  @Test
  void firstChangesAtTheSameTime_letOneWin_andTellTheOtherToReadAgain() {
    final StaffMember owner = StaffMember.owner(UUID.randomUUID());
    when(locations.find(location)).thenReturn(Optional.of(mock(LocationProfile.class)));
    when(locationSettings.findByLocationId(location)).thenReturn(Optional.empty());
    when(locationSettings.saveAndFlush(any()))
        .thenThrow(
            new DataIntegrityViolationException(
                "duplicate key uq_location_email_settings_tenant_id_location_id"));
    UUID customer = UUID.randomUUID();
    when(customers.find(customer))
        .thenReturn(Optional.of(new CustomerContacts.Contact(TestData.email(), "Bo")));
    when(preferences.findByUserId(customer)).thenReturn(Optional.empty());
    when(preferences.saveAndFlush(any()))
        .thenThrow(
            new DataIntegrityViolationException(
                "duplicate key uq_customer_email_preferences_tenant_id_user_id"));

    assertThatThrownBy(() -> settings.change(owner, location, ifMatch(0), QUIET))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.STALE_VERSION));
    assertThatThrownBy(() -> settings.choose(customer, false, null))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.STALE_VERSION));
    verifyNoInteractions(events);
  }

  @Test
  void storedSettings_needTheirOwnVersion_toChange() {
    final StaffMember owner = StaffMember.owner(UUID.randomUUID());
    LocationEmailSettings stored = new LocationEmailSettings(location);
    stored.choose(QUIET);
    when(locations.find(location)).thenReturn(Optional.of(mock(LocationProfile.class)));
    when(locationSettings.findByLocationId(location)).thenReturn(Optional.of(stored));

    assertThat(settings.forStaff(owner, location).version()).isEqualTo(1);
    assertThat(settings.forLocation(location)).isEqualTo(QUIET);
    assertThatThrownBy(() -> settings.change(owner, location, ifMatch(0), Choice.DEFAULT))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(PlatformErrorCode.PRECONDITION_FAILED);
  }

  @Test
  void managersOfOtherLocations_andUnknownLocations_areRefused() {
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));
    when(locations.find(location)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> settings.forStaff(elsewhere, location))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
    assertThatThrownBy(() -> settings.forStaff(StaffMember.owner(UUID.randomUUID()), location))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(PlatformErrorCode.NOT_FOUND);
    verify(locationSettings, never()).findByLocationId(any());
  }

  @Test
  void customers_getUpdatesUntilTheyTurnThemOff_andCanTurnThemBackOn() {
    UUID customer = UUID.randomUUID();
    CustomerEmailPreference stored = new CustomerEmailPreference(customer, false, false);
    when(preferences.findByUserId(customer)).thenReturn(Optional.empty(), Optional.of(stored));
    when(customers.find(any()))
        .thenReturn(Optional.of(new CustomerContacts.Contact(TestData.email(), "Bo")));

    assertThat(settings.wantsOrderUpdates(customer)).isTrue();
    assertThat(settings.wantsOrderUpdates(customer)).isFalse();
    settings.choose(customer, true, null);
    assertThat(stored.wantsOrderUpdates()).isTrue();

    UUID newcomer = UUID.randomUUID();
    when(preferences.findByUserId(newcomer)).thenReturn(Optional.empty());
    settings.choose(newcomer, false, null);
    verify(preferences).saveAndFlush(any(CustomerEmailPreference.class));
  }

  @Test
  void customerWhoseAccountIsGone_cannotChoose_andNothingIsSaved() {
    UUID gone = UUID.randomUUID();
    when(customers.find(gone)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> settings.choose(gone, false, null))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(PlatformErrorCode.NOT_FOUND);
    verify(preferences, never()).saveAndFlush(any());
  }

  private static IfMatch ifMatch(long version) {
    return IfMatch.require(IfMatch.etag(version).formattedTag());
  }
}
