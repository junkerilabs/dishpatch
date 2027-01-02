package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.identity.PayAccess;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.timeclock.domain.PayRate;
import dev.manish.dishpatch.timeclock.domain.TimeClockErrorCode;
import dev.manish.dishpatch.timeclock.infrastructure.PayRateRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What people earn by the hour (KAN-513), for whoever {@link PayAccess} lets know it. A till never
 * does, whoever entered their PIN there, and neither does a platform operator.
 */
@Service
public class PayRates {

  private final PayRateRepository rates;
  private final PayAccess access;
  private final AccountNames names;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param rates the rates
   * @param access who may know them
   * @param names the names behind user ids
   * @param events publishes audit events
   * @param clock the source of the current time
   */
  PayRates(
      PayRateRepository rates,
      PayAccess access,
      AccountNames names,
      ApplicationEventPublisher events,
      Clock clock) {
    this.rates = rates;
    this.access = access;
    this.names = names;
    this.events = events;
    this.clock = clock;
  }

  /**
   * What a person earns and earned.
   *
   * @param staff an owner, or a manager whom an owner allows it
   * @param userId the person
   * @return every rate, those that count no longer too
   * @throws DomainException with {@link TimeClockErrorCode#PAY_NOT_ALLOWED} for anybody else, or
   *     with {@link PlatformErrorCode#NOT_FOUND} when there is no such person they may see
   */
  @Transactional(readOnly = true)
  public Pay of(StaffMember staff, UUID userId) {
    requireSeesPay(staff);
    final boolean mayChange = access.changesPayOf(staff.userId(), userId);
    List<PayRate> all = rates.findByUserIdOrderByStartsOnDescSetAtDesc(userId);
    return new Pay(
        all,
        mayChange,
        access.seesPay(userId),
        all.stream()
            .flatMap(rate -> Stream.concat(Stream.of(rate.getSetBy()), rate.getEndedBy().stream()))
            .distinct()
            .collect(Collectors.toMap(Function.identity(), id -> names.ofUser(id).orElse(""))));
  }

  /**
   * Sets what a person earns from a day on. One that begins on the same day makes way for it.
   *
   * @param staff an owner, or a manager whom an owner allows it
   * @param userId the person
   * @param startsOn the first day, which may have passed: its hours then cost this much too
   * @param hourlyRate the amount for an hour
   * @return every rate after the change
   * @throws DomainException as {@link #of} does, also when the person isn't theirs to change
   */
  @Transactional
  public Pay set(StaffMember staff, UUID userId, LocalDate startsOn, BigDecimal hourlyRate) {
    requireChangeable(staff, userId);
    Instant now = clock.instant();
    Optional<PayRate> before =
        rates.findByUserIdInAndEndedAtIsNullOrderByStartsOnDesc(List.of(userId)).stream()
            .filter(rate -> rate.getStartsOn().equals(startsOn))
            .findFirst();
    if (before.filter(rate -> rate.getHourlyRate().compareTo(hourlyRate) == 0).isEmpty()) {
      before.ifPresent(rate -> {
        rate.end(staff.userId(), now);
        rates.saveAndFlush(rate);
      });
      PayRate rate = new PayRate(userId, startsOn, hourlyRate, staff.userId(), now);
      UniqueConstraints.save(
          () -> rates.saveAndFlush(rate),
          "uq_pay_rates_tenant_id_user_id_starts_on",
          () ->
              new DomainException(
                  PlatformErrorCode.STALE_VERSION,
                  "Another request changed this person's pay. Read it again."));
      events.publishEvent(AuditEvent.onUser("PAY_RATE_SET", userId));
    }
    return of(staff, userId);
  }

  /**
   * Takes a rate back, as if it had never been set. The one before it then counts on.
   *
   * @param staff an owner, or a manager whom an owner allows it
   * @param userId the person
   * @param rateId the rate
   * @return every rate after the change
   * @throws DomainException as {@link #set} does, or with {@link PlatformErrorCode#NOT_FOUND} when
   *     there is no such rate that counts
   */
  @Transactional
  public Pay remove(StaffMember staff, UUID userId, UUID rateId) {
    requireChangeable(staff, userId);
    PayRate rate =
        rates.findByUserIdInAndEndedAtIsNullOrderByStartsOnDesc(List.of(userId)).stream()
            .filter(each -> rateId.equals(each.getId()))
            .findFirst()
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such rate"));
    rate.end(staff.userId(), clock.instant());
    rates.saveAndFlush(rate);
    events.publishEvent(AuditEvent.onUser("PAY_RATE_REMOVED", userId));
    return of(staff, userId);
  }

  /** Checks that somebody sees what the people at their locations earn. */
  void requireSeesPay(StaffMember staff) {
    if (staff.operator() || staff.till().isPresent() || !access.seesPay(staff.userId())) {
      throw notAllowed();
    }
  }

  /** What an hour of some people costs, for whoever was let know it. */
  Wages wages(Collection<UUID> userIds) {
    return new Wages(
        rates.findByUserIdInAndEndedAtIsNullOrderByStartsOnDesc(userIds).stream()
            .collect(Collectors.groupingBy(PayRate::getUserId)));
  }

  private void requireChangeable(StaffMember staff, UUID userId) {
    requireSeesPay(staff);
    if (!access.changesPayOf(staff.userId(), userId)) {
      throw notAllowed();
    }
  }

  private static DomainException notAllowed() {
    return new DomainException(
        TimeClockErrorCode.PAY_NOT_ALLOWED,
        "Only an owner, or a manager whom an owner allows it for their staff, does this");
  }

  /**
   * What a person earns and earned.
   *
   * @param rates every rate, the one that begins last first
   * @param mayChange whether the caller may change them
   * @param seesPay whether the person sees what others earn
   * @param names the names of whoever set or ended them
   */
  public record Pay(
      List<PayRate> rates, boolean mayChange, boolean seesPay, Map<UUID, String> names) {}

  /**
   * What an hour of some people costs on each day.
   *
   * @param rates each person's rates that count, the one that begins last first
   */
  record Wages(Map<UUID, List<PayRate>> rates) {

    /** The rate of a day, or empty when the person has none yet. */
    Optional<BigDecimal> on(UUID userId, LocalDate day) {
      return rates.getOrDefault(userId, List.of()).stream()
          .filter(rate -> !rate.getStartsOn().isAfter(day))
          .findFirst()
          .map(PayRate::getHourlyRate);
    }
  }
}
