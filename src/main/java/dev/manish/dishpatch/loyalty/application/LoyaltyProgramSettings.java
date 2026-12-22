package dev.manish.dishpatch.loyalty.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.LoyaltySettings;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltySettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The loyalty program's settings for owners (KAN-126): whether it is on, its terms and the
 * locations it runs at. Every change is written to the audit log in the same transaction, and a
 * change to the tier settings schedules a tier refresh. Every change evicts the cached public
 * program ({@link LoyaltyProgram}).
 *
 * <p>Until an owner first saves them, the program runs on the defaults, read at version 0 without
 * writing a row. A saved row reads at its version plus one, so a client that read the defaults
 * cannot overwrite the first saved settings.
 */
@Service
public class LoyaltyProgramSettings {

  /** The audit action for a change; the target is the settings row. */
  static final String CHANGED = "LOYALTY_SETTINGS_CHANGED";

  private static final String ONE_PER_TENANT = "uq_loyalty_settings_tenant_id";

  private final LoyaltySettingsRepository settings;
  private final Locations locations;
  private final SchedulerClient scheduler;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param settings reads and saves the settings
   * @param locations tells whether a location exists
   * @param scheduler schedules tier refreshes
   * @param events records each change in the audit log
   * @param clock the time a tier refresh is scheduled for
   */
  public LoyaltyProgramSettings(
      LoyaltySettingsRepository settings,
      Locations locations,
      SchedulerClient scheduler,
      ApplicationEventPublisher events,
      Clock clock) {
    this.settings = settings;
    this.locations = locations;
    this.scheduler = scheduler;
    this.events = events;
    this.clock = clock;
  }

  /**
   * The program's settings and the version a change must name.
   *
   * @param enabled whether the program is on
   * @param signupBonus the points paid once with a member's first earning order
   * @param terms the program's terms
   * @param locationIds the locations it is limited to; empty for every location
   * @param version 0 for the defaults; for saved settings, the row version plus one
   */
  public record ProgramSettings(
      boolean enabled, int signupBonus, ProgramTerms terms, Set<UUID> locationIds, long version) {

    /**
     * Checks the parts and copies the locations.
     *
     * @throws NullPointerException if the terms or locations are null
     */
    public ProgramSettings {
      Objects.requireNonNull(terms, "terms");
      locationIds = Set.copyOf(locationIds);
    }
  }

  /**
   * Reads the settings.
   *
   * @return the saved settings, or the defaults at version 0
   */
  @Transactional(readOnly = true)
  public ProgramSettings get() {
    return settings.findCurrent().map(LoyaltyProgramSettings::view).orElseGet(() -> view(null));
  }

  /**
   * Replaces every setting. The first change of a program that runs on the defaults names version
   * 0.
   *
   * @param precondition the version the caller last read
   * @param enabled whether the program is on
   * @param signupBonus the points paid once with a member's first earning order, zero or more
   * @param terms the new terms, already checked
   * @param locationIds the locations to limit it to; empty for every location
   * @return the saved settings and their new version
   * @throws DomainException {@code PRECONDITION_FAILED} when the settings changed since the caller
   *     read them, and {@code LOYALTY_LOCATION_UNKNOWN} for a location the tenant does not have
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public ProgramSettings replace(
      IfMatch precondition,
      boolean enabled,
      int signupBonus,
      ProgramTerms terms,
      Set<UUID> locationIds) {
    if (!locationIds.stream().allMatch(locations::isActive)) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_LOCATION_UNKNOWN, "One of those locations doesn't exist.");
    }
    LoyaltySettings current =
        settings
            .findCurrent()
            .map(saved -> {
              precondition.check(saved.getVersion() + 1);
              return saved;
            })
            .orElseGet(() -> {
              precondition.check(0);
              return LoyaltySettings.defaults();
            });
    ProgramTerms before = current.terms();
    current.replace(enabled, signupBonus, terms, locationIds);
    LoyaltySettings written = save(current);
    events.publishEvent(
        new AuditEvent(
            CHANGED,
            AuditEvent.Outcome.SUCCESS,
            null,
            "loyalty_settings",
            written.getId().toString()));
    if (terms.tiersEnabled()
        && (!before.tiersEnabled() || before.tierWindowMonths() != terms.tierWindowMonths())) {
      RetierTask.schedule(scheduler, clock.instant());
    }
    return view(written);
  }

  private LoyaltySettings save(LoyaltySettings changed) {
    try {
      return settings.saveAndFlush(changed);
    } catch (DataIntegrityViolationException e) {
      // Another request saved the first settings at the same moment. A clash on an existing row
      // fails the version check instead, which the shared handler answers.
      if (e.getCause() instanceof ConstraintViolationException violation
          && ONE_PER_TENANT.equals(violation.getConstraintName())) {
        throw new DomainException(
            PlatformErrorCode.STALE_VERSION, "The settings were changed by another request.");
      }
      throw e;
    }
  }

  /** The settings as read, or the defaults for {@code null}. */
  private static ProgramSettings view(LoyaltySettings saved) {
    if (saved == null) {
      return new ProgramSettings(false, 0, ProgramTerms.DEFAULTS, Set.of(), 0);
    }
    return new ProgramSettings(
        saved.isEnabled(),
        saved.getSignupBonus(),
        saved.terms(),
        saved.locationIds(),
        saved.getVersion() + 1);
  }
}
