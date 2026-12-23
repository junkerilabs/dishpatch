package dev.manish.dishpatch.loyalty.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.application.LoyaltyTiers.TierDraft;
import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyCampaignRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyTierRepository;
import dev.manish.dishpatch.loyalty.infrastructure.MemberTiers;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Checks that only a change that can move members between tiers schedules the background tier
 * refresh, since a refresh locks every member row in batches.
 */
class LoyaltyTiersTest {

  private static final String NAME = TestData.title();
  private static final BigDecimal MULTIPLIER = new BigDecimal("1.50");

  private final LoyaltyTierRepository repository = mock(LoyaltyTierRepository.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final LoyaltyRewardRepository rewards = mock(LoyaltyRewardRepository.class);
  private final LoyaltyCampaignRepository campaigns = mock(LoyaltyCampaignRepository.class);
  private final LoyaltyTiers tiers =
      new LoyaltyTiers(
          repository,
          rewards,
          campaigns,
          mock(MemberTiers.class),
          scheduler,
          mock(ApplicationEventPublisher.class),
          Clock.systemUTC());

  static Stream<Arguments> updates() {
    return Stream.of(
        Arguments.of(
            "new name", new TierDraft(TestData.title(), 100, MULTIPLIER, null, true), false),
        Arguments.of(
            "new benefits", new TierDraft(NAME, 100, MULTIPLIER, "Free drink", true), false),
        Arguments.of(
            "new multiplier", new TierDraft(NAME, 100, new BigDecimal("2.00"), null, true), false),
        Arguments.of("new threshold", new TierDraft(NAME, 250, MULTIPLIER, null, true), true),
        Arguments.of("switched off", new TierDraft(NAME, 100, MULTIPLIER, null, false), true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("updates")
  void update_refreshesTiersOnlyWhenMembersCanMove(
      String change, TierDraft draft, boolean refreshes) {
    LoyaltyTier tier = savedTier();

    inTenant(id -> tiers.update(id, IfMatch.require("\"0\""), draft), tier);

    verifyRefresh(refreshes);
  }

  @ParameterizedTest(name = "active {0}")
  @MethodSource("onOff")
  void create_refreshesTiersOnlyForAnActiveTier(boolean active) {
    given(repository.saveAndFlush(any())).willAnswer(call -> withId(call.getArgument(0)));

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      tiers.create(new TierDraft(NAME, 100, MULTIPLIER, null, active));
    }

    verifyRefresh(active);
  }

  @ParameterizedTest(name = "active {0}")
  @MethodSource("onOff")
  void archive_refreshesTiersOnlyForAnActiveTier(boolean active) {
    LoyaltyTier tier = savedTier();
    tier.update(NAME, 100, MULTIPLIER, null, active);

    inTenant(id -> tiers.archive(id, IfMatch.require("\"0\"")), tier);

    verifyRefresh(active);
  }

  static Stream<Arguments> gates() {
    return Stream.of(
        Arguments.of("a reward", true, false), Arguments.of("a campaign", false, true));
  }

  @ParameterizedTest(name = "named by {0}")
  @MethodSource("gates")
  void switchingOffOrArchiving_aTierThatGatesSomething_isRefused(
      String by, boolean reward, boolean campaign) {
    LoyaltyTier tier = savedTier();
    given(rewards.existsByMinTierIdAndArchivedAtIsNull(tier.getId())).willReturn(reward);
    given(campaigns.existsByMinTierIdAndArchivedAtIsNull(tier.getId())).willReturn(campaign);

    assertInUse(() ->
        inTenant(
            id ->
                tiers.update(
                    id,
                    IfMatch.require("\"0\""),
                    new TierDraft(NAME, 100, MULTIPLIER, null, false)),
            tier));
    assertInUse(() -> inTenant(id -> tiers.archive(id, IfMatch.require("\"0\"")), tier));
    assertThat(tier.isActive()).isTrue();
    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @ParameterizedTest(name = "named by {0}")
  @MethodSource("gates")
  void renamingTheTierThatGatesSomething_isAllowed(String by, boolean reward, boolean campaign) {
    LoyaltyTier tier = savedTier();
    given(rewards.existsByMinTierIdAndArchivedAtIsNull(tier.getId())).willReturn(reward);
    given(campaigns.existsByMinTierIdAndArchivedAtIsNull(tier.getId())).willReturn(campaign);

    inTenant(
        id ->
            tiers.update(
                id,
                IfMatch.require("\"0\""),
                new TierDraft(TestData.title(), 100, MULTIPLIER, null, true)),
        tier);

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  private static void assertInUse(ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LoyaltyErrorCode.LOYALTY_TIER_IN_USE));
  }

  static Stream<Boolean> onOff() {
    return Stream.of(true, false);
  }

  private LoyaltyTier savedTier() {
    LoyaltyTier tier = withId(LoyaltyTier.create(NAME, 100, MULTIPLIER, null));
    given(repository.findLockedById(tier.getId())).willReturn(java.util.Optional.of(tier));
    given(repository.saveAndFlush(tier)).willReturn(tier);
    return tier;
  }

  private static LoyaltyTier withId(LoyaltyTier tier) {
    ReflectionTestUtils.setField(tier, "id", UUID.randomUUID());
    return tier;
  }

  private static void inTenant(Consumer<UUID> action, LoyaltyTier tier) {
    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      action.accept(tier.getId());
    }
  }

  private void verifyRefresh(boolean refreshes) {
    if (refreshes) {
      verify(scheduler).scheduleIfNotExists(any(SchedulableInstance.class));
    } else {
      verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
    }
  }
}
