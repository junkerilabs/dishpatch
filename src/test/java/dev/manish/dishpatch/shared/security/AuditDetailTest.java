package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The short text an audit event keeps about what changed (KAN-163). */
class AuditDetailTest {

  private static final AuditEvent EVENT =
      new AuditEvent("PLAN_CHANGED", AuditEvent.Outcome.SUCCESS, null, "plan", "p-1");

  @Test
  void summary_namesOnlyWhatDiffers() {
    String text =
        new ChangeSummary()
            .add("Name", "Starter", "Basic")
            .add("Offered", true, true)
            .add("Price", null, "39.00")
            .text();

    assertThat(text).isEqualTo("Name: Starter to Basic; Price: none to 39.00");
    assertThat(new ChangeSummary().add("Name", "a", "a").text()).isEqualTo("Nothing changed");
  }

  @Test
  void detail_isOneLineAndFitsTheColumn() {
    assertThat(EVENT.detail()).isNull();
    assertThat(EVENT.withDetail("  ").detail()).isNull();
    assertThat(EVENT.withDetail(" two\r\n lines ").detail()).isEqualTo("two lines");
    // Counted as the database counts, in characters and not in UTF-16 units.
    String noodles = Character.toString(0x1F35C).repeat(AuditEvent.MAX_DETAIL + 1);
    String cut = EVENT.withDetail(noodles).detail();
    assertThat(cut.codePointCount(0, cut.length())).isEqualTo(AuditEvent.MAX_DETAIL);
    assertThat(cut).endsWith("...").startsWith(noodles.substring(0, 2));
  }
}
