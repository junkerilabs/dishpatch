package dev.manish.dishpatch.loyalty.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.loyalty.application.ProgramReads.Program;
import dev.manish.dishpatch.loyalty.domain.Tier;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProgramReadsTest {

  private final Tier gold = new Tier(UUID.randomUUID(), "Gold", 50, new BigDecimal("1.25"), true);
  private final Program program =
      new Program(null, List.of(), Map.of(gold.id(), gold), Instant.parse("2026-12-23T12:00:00Z"));

  @Test
  void reachableMinimumTiers_areTheTierItself() {
    assertThat(program.minimumTier(gold.id())).isEqualTo(gold);
    assertThat(program.minimumTier(null)).isNull();
  }

  @Test
  void minimumTiersThatAreOffOrArchived_keepTheGateShut() {
    // A tier that is off or archived is not among the program's tiers (KAN-263).
    UUID gone = UUID.randomUUID();

    Tier minimum = program.minimumTier(gone);

    assertThat(program.tier(gone)).isNull();
    assertThat(minimum).isNotNull();
    assertThat(minimum.id()).isEqualTo(gone);
    assertThat(minimum.active()).isFalse();
    // Not even a member at the top tier meets it, while no minimum at all would let anyone in.
    assertThat(Tier.meets(minimum, Optional.of(gold), true)).isFalse();
    assertThat(Tier.meets(null, Optional.empty(), true)).isTrue();
  }
}
