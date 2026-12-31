package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.sql.SQLException;
import java.time.Clock;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

/** The failures of the printer service that the database tests cannot provoke. */
class PrintersTest {

  private final PrinterRepository repository = mock(PrinterRepository.class);
  private final Locations locations = mock(Locations.class);
  private final Printers printers =
      new Printers(
          repository,
          mock(PrinterStations.class),
          locations,
          mock(PrintingSettings.class),
          mock(PrintRequests.class),
          mock(ApplicationEventPublisher.class),
          mock(PlatformTransactionManager.class),
          new BCryptPasswordEncoder(4),
          Clock.systemUTC());

  @Test
  void add_otherConstraintFails_isNotReportedAsDuplicate() {
    // The location was archived between the check and the insert, so its foreign key failed.
    DataIntegrityViolationException fkFailure =
        new DataIntegrityViolationException(
            "insert failed",
            new ConstraintViolationException(
                "fk", new SQLException(), "fk_printers_tenant_id_location_id"));
    given(locations.isActive(any())).willReturn(true);
    given(repository.saveAndFlush(any())).willThrow(fkFailure);

    assertThatThrownBy(() -> add()).isSameAs(fkFailure);
  }

  @Test
  void add_failureWithoutConstraintName_isRethrown() {
    DataIntegrityViolationException failure = new DataIntegrityViolationException("unknown");
    given(locations.isActive(any())).willReturn(true);
    given(repository.saveAndFlush(any())).willThrow(failure);

    assertThatThrownBy(() -> add()).isSameAs(failure);
  }

  @Test
  void archivedLocation_printerById_isNotFound_andNothingIsRead() {
    given(locations.isActive(any())).willReturn(false);
    UUID locationId = UUID.randomUUID();
    UUID printerId = UUID.randomUUID();

    assertThatThrownBy(() -> printers.get(locationId, printerId))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    assertThatThrownBy(() -> printers.remove(locationId, printerId))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    verifyNoInteractions(repository);
  }

  private void add() {
    printers.add(UUID.randomUUID(), "A1", "Kitchen", PrinterRole.KITCHEN, UUID.randomUUID());
  }
}
