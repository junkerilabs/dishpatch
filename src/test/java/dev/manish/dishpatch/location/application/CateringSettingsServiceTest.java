package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.CardPayments;
import dev.manish.dishpatch.location.CardPayments.CardSetup;
import dev.manish.dishpatch.location.application.CateringSettingsService.Terms;
import dev.manish.dishpatch.location.application.CateringSettingsService.Versioned;
import dev.manish.dishpatch.location.domain.CateringRules;
import dev.manish.dishpatch.location.domain.CateringSettings;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.infrastructure.CateringSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

class CateringSettingsServiceTest {

  private static final IfMatch NEVER_SET = IfMatch.require("\"0\"");
  private static final CateringRules RULES =
      new CateringRules(true, 2, 60, 180, new BigDecimal("100.00"), null, 4);
  private static final List<OpeningWindow> HOURS =
      List.of(new OpeningWindow(DayOfWeek.FRIDAY, LocalTime.of(10, 0), LocalTime.of(16, 0)));

  private final UUID location = UUID.randomUUID();
  private final StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(location));
  private final CateringSettingsRepository settings = mock(CateringSettingsRepository.class);
  private final PublicLocationCache locations = mock(PublicLocationCache.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final CardPayments cards = mock(CardPayments.class);
  private final CateringSettingsService catering =
      new CateringSettingsService(settings, locations, new AcceptedPayments(cards), events);

  @BeforeEach
  void activeLocation() {
    PublicLocation active = mock(PublicLocation.class);
    when(active.timeZone()).thenReturn(ZoneId.of("America/New_York"));
    when(active.currency()).thenReturn(Currency.getInstance("USD"));
    when(active.settings()).thenReturn(LocationSettings.defaults());
    when(locations.get(location)).thenReturn(active);
  }

  @Test
  void read_beforeAnythingWasSet_isOffWithTheDefaults() {
    Versioned read = catering.read(manager, location);

    assertThat(read.rules()).isEqualTo(CateringRules.DEFAULT);
    assertThat(read.rules().enabled()).isFalse();
    assertThat(read.rules().daysAhead()).isEqualTo(14);
    assertThat(read.hours()).isEmpty();
    assertThat(read.version()).isZero();
  }

  @Test
  void terms_offerCatering_onlyWhileTheLocationCanTakeTheOnlinePaymentItNeeds() {
    CateringSettings stored = new CateringSettings(location);
    stored.change(RULES, HOURS);
    when(settings.findByLocationId(location)).thenReturn(Optional.of(stored));
    when(cards.setup(location)).thenReturn(Optional.empty());

    Terms off = catering.terms(location);

    assertThat(off.offered()).isFalse();
    assertThat(off.settings().rules()).isEqualTo(RULES);
    when(cards.setup(location)).thenReturn(Optional.of(new CardSetup("pk_test_1", "acct_1")));
    assertThat(catering.terms(location).offered()).isTrue();

    stored.change(CateringRules.DEFAULT, List.of());
    assertThat(catering.terms(location).offered()).isFalse();
  }

  @Test
  void change_savesTheSettings_andPutsItInTheAuditLog() {
    when(settings.saveAndFlush(any())).thenAnswer(saved -> saved.getArgument(0));

    Versioned changed = catering.change(manager, location, NEVER_SET, RULES, HOURS);

    assertThat(changed.rules()).isEqualTo(RULES);
    assertThat(changed.hours()).isEqualTo(HOURS);
    assertThat(changed.version()).isEqualTo(1);
    verify(events)
        .publishEvent(
            new AuditEvent(
                "CATERING_SETTINGS_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                manager.userId(),
                "location",
                location.toString()));
  }

  @Test
  void change_readBeforeSomeoneElsesChange_isRefused() {
    when(settings.findByLocationId(location))
        .thenReturn(Optional.of(new CateringSettings(location)));
    assertThatThrownBy(() -> catering.change(manager, location, NEVER_SET, RULES, HOURS))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.PRECONDITION_FAILED));
    verify(settings, never()).saveAndFlush(any());

    // Two first writes at once: the database lets one win.
    when(settings.findByLocationId(location)).thenReturn(Optional.empty());
    when(settings.saveAndFlush(any()))
        .thenThrow(
            new DataIntegrityViolationException("uq_catering_settings_tenant_id_location_id"));
    assertThatThrownBy(() -> catering.change(manager, location, NEVER_SET, RULES, HOURS))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.STALE_VERSION));
    verifyNoInteractions(events);
  }

  @Test
  void managerOfAnotherLocation_canNeitherReadNorChange() {
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));

    assertThatThrownBy(() -> catering.read(elsewhere, location))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationScopeErrorCode.LOCATION_NOT_ASSIGNED));
    assertThatThrownBy(() -> catering.change(elsewhere, location, NEVER_SET, RULES, HOURS))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationScopeErrorCode.LOCATION_NOT_ASSIGNED));
  }

  @Test
  void settings_cannotTurnCateringOnWithoutHours() {
    CateringSettings stored = new CateringSettings(location);

    assertThatIllegalArgumentException().isThrownBy(() -> stored.change(RULES, List.of()));
    assertThat(stored.getRules()).isEqualTo(CateringRules.DEFAULT);
  }
}
