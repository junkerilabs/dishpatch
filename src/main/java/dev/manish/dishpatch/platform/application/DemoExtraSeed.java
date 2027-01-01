package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.platform.domain.ExtraSubscription;
import dev.manish.dishpatch.platform.infrastructure.ExtraOfferRepository;
import dev.manish.dishpatch.platform.infrastructure.ExtraSubscriptionRepository;
import dev.manish.dishpatch.shared.seed.DemoSeed;
import dev.manish.dishpatch.shared.seed.DemoSeedConfiguration;
import dev.manish.dishpatch.shared.seed.DemoSeedStep;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Turns every paid extra on for the demo restaurant, so a till can be paired there (KAN-412). */
@Component
@Profile(DemoSeedConfiguration.PROFILE)
@Order(210)
public class DemoExtraSeed implements DemoSeedStep {

  private final ExtraOfferRepository offers;
  private final ExtraSubscriptionRepository subscriptions;
  private final Clock clock;

  /**
   * Creates the step.
   *
   * @param offers what each extra costs
   * @param subscriptions the extras the restaurant has
   * @param clock the source of the current time
   */
  public DemoExtraSeed(
      ExtraOfferRepository offers, ExtraSubscriptionRepository subscriptions, Clock clock) {
    this.offers = offers;
    this.subscriptions = subscriptions;
    this.clock = clock;
  }

  @Override
  @Transactional
  public DemoSeed seed(DemoSeed demo) {
    ExtraSubscription.Change on =
        new ExtraSubscription.Change(SubscriptionStatus.ACTIVE, null, null, null, null);
    for (Extra extra : Extra.values()) {
      UUID locationId = extra.perLocation() ? demo.locationId() : null;
      if (subscriptions.findByExtraAndLocationId(extra, locationId).isEmpty()) {
        subscriptions.saveAndFlush(
            new ExtraSubscription(
                extra, locationId, offers.getByExtra(extra).getTerms(), on, clock.instant()));
      }
    }
    return demo;
  }
}
