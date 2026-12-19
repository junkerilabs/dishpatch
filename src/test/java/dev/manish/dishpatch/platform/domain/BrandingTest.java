package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class BrandingTest {

  @Test
  void branding_lowerCasesTheColorAndKeepsLinks() {
    Branding branding =
        new Branding("https://cdn.example.com/a.png", "#ABCDEF", null, "https://example.com/p");

    assertThat(branding.brandColor()).isEqualTo("#abcdef");
    assertThat(branding.logoUrl()).isEqualTo("https://cdn.example.com/a.png");
    assertThat(branding.termsUrl()).isNull();
  }

  @Test
  void branding_badPart_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Branding("http://cdn.example.com/a.png", null, null, null));
    assertThatIllegalArgumentException().isThrownBy(() -> new Branding(null, "#abcde", null, null));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Branding(null, null, "https://exa mple.com", null));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Branding(null, null, null, "https:///no-host"));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Branding("https://" + "a".repeat(2048), null, null, null));
  }

  @Test
  void tenant_changeBranding_replacesEveryPart() {
    Tenant tenant = new Tenant("t", "T");
    tenant.changeBranding(new Branding(null, "#000000", "https://example.com/t", null));

    assertThat(tenant.getBranding().brandColor()).isEqualTo("#000000");

    tenant.changeBranding(Branding.NONE);
    assertThat(tenant.getBranding()).isEqualTo(Branding.NONE);
  }
}
