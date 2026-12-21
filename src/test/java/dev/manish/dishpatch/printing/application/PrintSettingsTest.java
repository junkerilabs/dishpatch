package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.infrastructure.PrinterSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

/** The failures the database tests cannot provoke, such as two first saves at once. */
class PrintSettingsTest {

  private final PrinterSettingsRepository repository = mock(PrinterSettingsRepository.class);
  private final Locations locations = mock(Locations.class);
  private final PrintSettings settings =
      new PrintSettings(repository, locations, mock(ApplicationEventPublisher.class));

  @Test
  void replace_firstSaveLosesTheRace_isStaleVersion() {
    given(locations.isActive(any())).willReturn(true);
    given(repository.findByLocationId(any())).willReturn(Optional.empty());
    given(repository.saveAndFlush(any()))
        .willThrow(failure("uq_printer_settings_tenant_id_location_id"));

    assertThatThrownBy(this::replace)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.STALE_VERSION));
  }

  @Test
  void replace_otherConstraintFails_isNotReportedAsStale() {
    // The location was archived between the check and the insert, so its foreign key failed.
    DataIntegrityViolationException fkFailure =
        failure("fk_printer_settings_tenant_id_location_id");
    given(locations.isActive(any())).willReturn(true);
    given(repository.findByLocationId(any())).willReturn(Optional.empty());
    given(repository.saveAndFlush(any())).willThrow(fkFailure);

    assertThatThrownBy(this::replace).isSameAs(fkFailure);
  }

  private static DataIntegrityViolationException failure(String constraint) {
    return new DataIntegrityViolationException(
        "insert failed",
        new ConstraintViolationException("insert failed", new SQLException(), constraint));
  }

  private void replace() {
    settings.replace(UUID.randomUUID(), IfMatch.require("\"0\""), PrintOptions.DEFAULT);
  }
}
