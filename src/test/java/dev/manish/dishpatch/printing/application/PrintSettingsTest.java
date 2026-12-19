package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.infrastructure.ActiveLocations;
import dev.manish.dishpatch.printing.infrastructure.PrinterSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

/** The race the database tests cannot provoke: two first saves of one location at once. */
class PrintSettingsTest {

  @Test
  void replace_firstSaveLosesTheRace_isStaleVersion() {
    PrinterSettingsRepository repository = mock(PrinterSettingsRepository.class);
    ActiveLocations locations = mock(ActiveLocations.class);
    given(locations.contains(any())).willReturn(true);
    given(repository.findByLocationId(any())).willReturn(Optional.empty());
    given(repository.saveAndFlush(any()))
        .willThrow(
            new DataIntegrityViolationException("uq_printer_settings_tenant_id_location_id"));
    PrintSettings settings =
        new PrintSettings(repository, locations, mock(ApplicationEventPublisher.class));

    assertThatThrownBy(() ->
            settings.replace(UUID.randomUUID(), IfMatch.require("\"0\""), PrintOptions.DEFAULT))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.STALE_VERSION));
  }
}
