package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.PairedPrograms;
import dev.manish.dishpatch.identity.PairedPrograms.PairedProgram;
import dev.manish.dishpatch.location.LocationHours;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Notices when a paired program stops (KAN-440): the one beside a till that is not ours, or the one
 * that reads order emails. Nobody works at them, so the location's screens say it and the owners
 * get an email. Both only while the location is open, when somebody misses what they bring.
 */
@Service
public class ProgramWarnings {

  /** How long a program may be quiet, or in trouble. It checks in every minute. */
  static final Duration QUIET = Duration.ofMinutes(5);

  /** One that keeps stopping and starting makes no more than one email in this time. */
  static final Duration BETWEEN_EMAILS = Duration.ofHours(1);

  private final PairedPrograms programs;
  private final LocationHours hours;
  private final OwnerContacts owners;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param programs when each program was heard
   * @param hours when the locations are open
   * @param owners the restaurant's owners
   * @param clock the time
   */
  public ProgramWarnings(
      PairedPrograms programs, LocationHours hours, OwnerContacts owners, Clock clock) {
    this.programs = programs;
    this.hours = hours;
    this.owners = owners;
    this.clock = clock;
  }

  /**
   * The programs that stopped at a location, for its screens.
   *
   * @param locationId the location
   * @return those that stopped; empty while the location is closed
   */
  @Transactional(readOnly = true)
  public List<Stopped> at(UUID locationId) {
    return stopped(program -> program.locationId().equals(locationId));
  }

  /**
   * Has the owners of the current restaurant emailed about each program, once for each stop.
   *
   * @param scheduler schedules the emails: that of the running job, which is built before it
   */
  @Transactional
  public void tellOwners(SchedulerClient scheduler) {
    Instant now = clock.instant();
    stopped(program -> true).stream()
        .filter(stop ->
            stop.program()
                .warnedAt()
                .filter(
                    told -> told.isAfter(stop.since()) || told.isAfter(now.minus(BETWEEN_EMAILS)))
                .isEmpty())
        .forEach(stop -> {
          for (UUID owner : owners.activeOwnerIds()) {
            ProgramStoppedTask task = ProgramStoppedTask.of(stop, owner);
            scheduler.scheduleIfNotExists(
                ProgramStoppedTask.TASK.instance(task.instanceId()).data(task).scheduledTo(now));
          }
          programs.warned(stop.program().id(), now);
        });
  }

  private List<Stopped> stopped(Predicate<PairedProgram> which) {
    Instant now = clock.instant();
    return programs.all().stream()
        .filter(which)
        .map(program -> stop(program, now))
        .flatMap(Optional::stream)
        .toList();
  }

  private Optional<Stopped> stop(PairedProgram program, Instant now) {
    Instant latest = now.minus(QUIET);
    Optional<Stopped> stop =
        program.heardAt().isBefore(latest)
            ? Optional.of(new Stopped(program, program.heardAt(), Optional.empty()))
            : program
                .problem()
                .filter(problem -> problem.since().isBefore(latest))
                .map(problem -> new Stopped(program, problem.since(), Optional.of(problem.text())));
    // A computer that is off at night gets as long after opening to start.
    return stop.filter(found ->
        hours
            .openSince(program.locationId(), now)
            .filter(opened -> opened.isBefore(latest))
            .isPresent());
  }

  /**
   * A program that stopped.
   *
   * @param program the program
   * @param since when it was last heard, or when it first said that something was wrong
   * @param problem what it said; empty when it is silent
   */
  public record Stopped(PairedProgram program, Instant since, Optional<String> problem) {}
}
