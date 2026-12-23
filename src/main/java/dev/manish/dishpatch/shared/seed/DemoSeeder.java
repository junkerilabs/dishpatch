package dev.manish.dishpatch.shared.seed;

import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

/** Runs the modules' demo seed steps in order, and never with the {@code prod} profile. */
public class DemoSeeder {

  /** The profile of staging and production, where the seed refuses to run. */
  static final String PROD_PROFILE = "prod";

  private static final Logger LOG = LoggerFactory.getLogger(DemoSeeder.class);

  private final List<DemoSeedStep> steps;
  private final Environment environment;

  /**
   * Creates the seeder.
   *
   * @param steps the modules' steps, in order
   * @param environment tells whether the {@code prod} profile is on
   */
  public DemoSeeder(List<DemoSeedStep> steps, Environment environment) {
    this.steps = List.copyOf(steps);
    this.environment = environment;
  }

  /**
   * Makes whatever demo data is missing.
   *
   * @return what the steps built or found
   * @throws IllegalStateException with the {@code prod} profile on
   */
  public DemoSeed seed() {
    if (environment.matchesProfiles(PROD_PROFILE)) {
      throw new IllegalStateException(
          "The demo seed never runs with the %s profile".formatted(PROD_PROFILE));
    }
    DemoSeed demo = DemoSeed.NOTHING;
    for (DemoSeedStep step : steps) {
      demo = run(step, demo);
    }
    LOG.info("Demo data is ready in tenant {}", demo.tenantId());
    return demo;
  }

  @SuppressWarnings("try")
  private static DemoSeed run(DemoSeedStep step, DemoSeed demo) {
    if (demo.tenantId() == null) {
      return step.seed(demo);
    }
    try (TenantContext.Scope scope = TenantContext.open(demo.tenantId())) {
      return step.seed(demo);
    }
  }
}
