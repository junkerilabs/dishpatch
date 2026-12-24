package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.location.domain.CateringRules;
import dev.manish.dishpatch.location.domain.CateringSettings;
import dev.manish.dishpatch.location.domain.CateringTimes;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.location.infrastructure.CateringSettingsRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Works out when a location hands catering orders over (KAN-304), for the storefront's list of
 * times and for the checks at checkout, so the two never disagree.
 */
@Service
public class CateringSchedule {

  private final CateringSettingsRepository settings;
  private final SpecialHoursRepository specialHours;

  /**
   * Creates the service.
   *
   * @param settings the locations' catering settings
   * @param specialHours the dates locations close or keep other hours on
   */
  CateringSchedule(CateringSettingsRepository settings, SpecialHoursRepository specialHours) {
    this.settings = settings;
    this.specialHours = specialHours;
  }

  /**
   * What a location accepts and when, at one moment.
   *
   * @param location the location
   * @param now the moment
   * @return its rules and times; a location that never set any takes no catering orders
   */
  @Transactional(readOnly = true)
  public Offer at(PublicLocation location, Instant now) {
    Optional<CateringSettings> stored = settings.findByLocationId(location.id());
    CateringRules rules = stored.map(CateringSettings::getRules).orElse(CateringRules.DEFAULT);
    List<OpeningWindow> hours = stored.map(CateringSettings::getHours).orElse(List.of());
    LocalDate today = now.atZone(location.timeZone()).toLocalDate();
    // The storefront's copy holds a month of special hours; catering can be ordered for longer.
    Map<LocalDate, Optional<OpeningWindow>> special =
        rules.enabled()
            ? specialHours
                .findByLocationIdAndDateBetweenOrderByDate(
                    location.id(), today.minusDays(1), today.plusDays(rules.daysAhead() + 1L))
                .stream()
                .collect(Collectors.toMap(SpecialHours::getDate, SpecialHours::window))
            : Map.of();
    return new Offer(
        rules,
        new CateringTimes(
            location.timeZone(),
            rules,
            hours,
            special,
            Objects.requireNonNullElse(location.closedUntil(), BusinessHours.NOT_CLOSED),
            now));
  }

  /**
   * A location's catering at one moment.
   *
   * @param rules what it accepts
   * @param times when it hands orders over
   */
  public record Offer(CateringRules rules, CateringTimes times) {}
}
