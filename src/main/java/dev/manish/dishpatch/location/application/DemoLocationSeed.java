package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.seed.DemoSeed;
import dev.manish.dishpatch.shared.seed.DemoSeedConfiguration;
import dev.manish.dishpatch.shared.seed.DemoSeedStep;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The demo seed's location (KAN-27), open every day from 09:00 to 22:00. */
@Component
@Profile(DemoSeedConfiguration.PROFILE)
@Order(200)
public class DemoLocationSeed implements DemoSeedStep {

  /** The demo location's slug. */
  public static final String SLUG = "main";

  private static final Logger LOG = LoggerFactory.getLogger(DemoLocationSeed.class);

  // 555-0100 to 555-0199 are fictional numbers in every North American area code.
  private static final NewLocation LOCATION =
      new NewLocation(
          SLUG,
          "Demo Kitchen",
          new PostalAddress("100 Main Street", null, "Springfield", "IL", "62701", "US"),
          "+12175550100",
          "America/Chicago",
          "USD",
          "DEMO-");

  private static final List<OpeningWindow> WEEK =
      Arrays.stream(DayOfWeek.values())
          .map(day -> new OpeningWindow(day, LocalTime.of(9, 0), LocalTime.of(22, 0)))
          .toList();

  private final LocationRepository locations;
  private final LocationManagement management;

  /**
   * Creates the step.
   *
   * @param locations finds a location made by an earlier run
   * @param management opens the location and sets its hours
   */
  public DemoLocationSeed(LocationRepository locations, LocationManagement management) {
    this.locations = locations;
    this.management = management;
  }

  @Override
  @Transactional
  public DemoSeed seed(DemoSeed demo) {
    Optional<Location> existing = locations.findBySlug(SLUG);
    if (existing.isPresent()) {
      LOG.info("Demo location {} already exists; keeping it", SLUG);
      return demo.withLocationId(existing.get().getId());
    }
    AdminLocation created = management.create(LOCATION);
    management.replaceWeeklyHours(
        created.id(), new IfMatch(List.of(IfMatch.etag(created.version()))), WEEK);
    LOG.info("Created demo location {}", SLUG);
    return demo.withLocationId(created.id());
  }
}
