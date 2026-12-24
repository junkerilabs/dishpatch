package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.LocationActivity;
import dev.manish.dishpatch.location.infrastructure.LocationActivityRows;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A restaurant's locations as its page in the console shows them (KAN-320). */
@Service
public class LocationOverview {

  /** How far back a location's recent orders are counted. */
  private static final Duration RECENT = Duration.ofDays(30);

  private final LocationManagement locations;
  private final LocationActivityRows activity;
  private final Clock clock;

  /**
   * Creates the reader.
   *
   * @param locations reads the locations
   * @param activity reads their orders and payouts
   * @param clock the end of the last 30 days
   */
  public LocationOverview(
      LocationManagement locations, LocationActivityRows activity, Clock clock) {
    this.locations = locations;
    this.activity = activity;
    this.clock = clock;
  }

  /**
   * Pages the bound tenant's open locations with their activity.
   *
   * @param pageable the page, with an allowed order
   * @return one page
   */
  @Transactional(readOnly = true)
  public Page<ActiveLocation> list(Pageable pageable) {
    Page<AdminLocation> page = locations.listAll(pageable);
    List<UUID> ids = page.map(AdminLocation::id).getContent();
    Map<UUID, LocationActivity> byId = activity.find(ids, clock.instant().minus(RECENT));
    return page.map(location ->
        new ActiveLocation(
            location,
            byId.getOrDefault(location.id(), new LocationActivity(location.id(), false, 0))));
  }

  /**
   * A location with its activity.
   *
   * @param location the location
   * @param activity its orders and payouts
   */
  public record ActiveLocation(AdminLocation location, LocationActivity activity) {}
}
