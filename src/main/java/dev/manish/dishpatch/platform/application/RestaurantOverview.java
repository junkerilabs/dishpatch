package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.RestaurantFilter;
import dev.manish.dishpatch.platform.domain.RestaurantSummary;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant;
import dev.manish.dishpatch.platform.infrastructure.RestaurantRows;
import java.time.Clock;
import java.time.Duration;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The console's lists of every restaurant (KAN-320). */
@Service
public class RestaurantOverview {

  /** How far back a restaurant's recent orders are counted. */
  private static final Duration RECENT = Duration.ofDays(30);

  private final RestaurantRows rows;
  private final Clock clock;

  /**
   * Creates the reader.
   *
   * @param rows reads the lists
   * @param clock the end of the last 30 days
   */
  public RestaurantOverview(RestaurantRows rows, Clock clock) {
    this.rows = rows;
    this.clock = clock;
  }

  /**
   * Pages restaurants with their plan, domain, payouts and recent orders.
   *
   * @param filter which restaurants
   * @param pageable the page, with an allowed order
   * @return one page
   */
  @Transactional(readOnly = true)
  public Page<RestaurantSummary> list(RestaurantFilter filter, Pageable pageable) {
    return rows.list(filter, pageable, clock.instant().minus(RECENT));
  }

  /**
   * Pages the restaurants that need an operator, the one that has waited longest first.
   *
   * @param pageable the page; its sort is ignored
   * @return one page
   */
  @Transactional(readOnly = true)
  public Page<WaitingRestaurant> waiting(Pageable pageable) {
    return rows.waiting(pageable);
  }
}
