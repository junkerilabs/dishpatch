package dev.manish.dishpatch.platform.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.platform.application.SiteDesigns.DesignView;
import dev.manish.dishpatch.platform.application.SitePreviews.PreviewLink;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.platform.domain.SiteContent.Section;
import dev.manish.dishpatch.platform.domain.SiteContent.SectionType;
import dev.manish.dishpatch.platform.domain.SiteDesignErrorCode;
import dev.manish.dishpatch.platform.domain.SiteLook;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Preview links: what they show, for how long and to whom (KAN-311). */
class SitePreviewsTest {

  private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
  private static final SiteLook SMOKE =
      new SiteLook(
          SiteLook.Theme.SMOKE,
          SiteLook.Header.MINIMAL,
          SiteLook.Top.SILENT_VIDEO,
          SiteLook.Footer.COLUMNS,
          SiteLook.Menu.PRINTED_MENU);

  private final UUID tenant = UUID.randomUUID();
  private final SiteDesigns designs = mock(SiteDesigns.class);
  private final SecretCipher cipher = ThrowawayKeysets.cipher(ThrowawayKeysets.generate());

  @BeforeEach
  void aDraftWithOneSectionOff() {
    SiteContent draft =
        new SiteContent(
            null, List.of(section(SectionType.STORY, true), section(SectionType.GALLERY, false)));
    given(designs.view())
        .willReturn(
            new DesignView(
                SiteLook.DEFAULT,
                draft,
                SiteContent.NONE,
                List.of(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                1));
  }

  @Test
  void aLink_showsTheDraftsShownSections_withTheRestaurantsLookOrTheOneItTriesOut() {
    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      PreviewLink link = at(NOW).create(Optional.empty());

      assertThat(link.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(1)));
      assertThat(link.token()).matches("[A-Za-z0-9_-]+");
      assertThat(link).hasToString("PreviewLink[expiresAt=2026-12-24T13:00:00Z]");
      assertThat(at(NOW).open(link.token()).look()).isEqualTo(SiteLook.DEFAULT);
      assertThat(at(NOW).open(link.token()).content().sections())
          .extracting(Section::type)
          .containsExactly(SectionType.STORY);
      String trial = at(NOW).create(Optional.of(SMOKE)).token();
      // Saving a look leaves the draft unpublished, so its trial shows the published content.
      assertThat(at(NOW).open(trial).look()).isEqualTo(SMOKE);
      assertThat(at(NOW).open(trial).content()).isEqualTo(SiteContent.NONE);
    }
  }

  @Test
  void aLinkThatRanOut_orWasChanged_orIsAnotherRestaurants_showsNothing() {
    String token;
    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      token = at(NOW).create(Optional.empty()).token();
      assertThat(at(NOW.plusSeconds(3599)).open(token)).isNotNull();
      assertRefused(at(NOW.plusSeconds(3600)), token);
      assertRefused(at(NOW), "A%s".formatted(token));
      assertRefused(at(NOW), "not a token");
    }
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      assertRefused(at(NOW), token);
    }
  }

  private static void assertRefused(SitePreviews previews, String token) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> previews.open(token))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(SiteDesignErrorCode.SITE_PREVIEW_EXPIRED));
  }

  private SitePreviews at(Instant now) {
    return new SitePreviews(designs, cipher, JsonMapper.shared(), Clock.fixed(now, ZoneOffset.UTC));
  }

  private static Section section(SectionType type, boolean enabled) {
    return new Section(type, enabled, null, null, null, null, null, null);
  }
}
