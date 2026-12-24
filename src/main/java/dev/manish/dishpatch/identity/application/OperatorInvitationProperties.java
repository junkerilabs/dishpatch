package dev.manish.dishpatch.identity.application;

import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Platform operator invitation settings under {@code dishpatch.identity.operator-invitations}
 * (KAN-321).
 *
 * @param url the console page where a new operator chooses a password; the email links to it with
 *     the token in a {@code token} query parameter. Without one, nobody can be invited
 * @param tokenTimeToLive how long the link works; shorter than a staff invitation, because an
 *     operator can reach every restaurant
 */
@Validated
@ConfigurationProperties("dishpatch.identity.operator-invitations")
public record OperatorInvitationProperties(
    @Nullable URI url,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 7) @DefaultValue("24h")
        Duration tokenTimeToLive) {

  /**
   * Whether there is a page to link to. An empty setting binds as an empty address, not as none.
   *
   * @return true once a full address is set
   */
  boolean hasPage() {
    return url != null && url.isAbsolute();
  }
}
