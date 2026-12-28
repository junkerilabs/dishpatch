package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.application.SiteDesigns.DesignView;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.platform.domain.SiteDesignErrorCode;
import dev.manish.dishpatch.platform.domain.SiteHtmlBlock;
import dev.manish.dishpatch.platform.domain.SiteLook;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Private links that open the storefront with a design that is not live yet (KAN-311). The link's
 * token says when it runs out and, for an operator trying out a look, which one; it is sealed with
 * the application's authenticated encryption and bound to the restaurant, so nobody can make,
 * change or extend one, and nothing has to be stored or cleaned up. It always shows the draft as it
 * is when the link is opened.
 */
@Service
public class SitePreviews {

  /** How long a link works. */
  static final Duration LIFETIME = Duration.ofHours(1);

  private final SiteDesigns designs;
  private final SecretCipher cipher;
  private final JsonMapper json;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param designs the design to preview
   * @param cipher seals and opens tokens
   * @param json writes and reads what a token says
   * @param clock when a link runs out
   */
  public SitePreviews(SiteDesigns designs, SecretCipher cipher, JsonMapper json, Clock clock) {
    this.designs = designs;
    this.cipher = cipher;
    this.json = json;
    this.clock = clock;
  }

  /**
   * Makes a link to the bound tenant's draft, or to its published content with another look.
   *
   * @param look a look to try out without saving it, or empty for the restaurant's own
   * @return the link's token and when it stops working
   */
  public PreviewLink create(Optional<SiteLook> look) {
    Instant expiresAt = clock.instant().plus(LIFETIME);
    String sealed =
        cipher.encrypt(
            json.writeValueAsString(new Terms(expiresAt.getEpochSecond(), look.orElse(null))),
            context());
    return new PreviewLink(urlSafe(sealed), Instant.ofEpochSecond(expiresAt.getEpochSecond()));
  }

  /**
   * Opens a link.
   *
   * @param token the token from the link
   * @return what to show
   * @throws DomainException with {@code SITE_PREVIEW_EXPIRED} when the link ran out, was changed or
   *     belongs to another restaurant
   */
  public Preview open(String token) {
    Terms terms = termsOf(token);
    if (!clock.instant().isBefore(Instant.ofEpochSecond(terms.expiresAt()))) {
      throw expired();
    }
    DesignView design = designs.view();
    boolean ownLook = terms.look() == null;
    SiteContent shown = (ownLook ? design.draft() : design.published()).shown();
    return new Preview(
        ownLook ? design.look() : terms.look(), shown, shown.blocksShown(design.htmlBlocks()));
  }

  private Terms termsOf(String token) {
    try {
      return json.readValue(
          cipher.decrypt(token.replace('-', '+').replace('_', '/'), context()), Terms.class);
    } catch (IllegalStateException notOurs) {
      throw expired();
    }
  }

  private static DomainException expired() {
    return new DomainException(
        SiteDesignErrorCode.SITE_PREVIEW_EXPIRED, "Ask for a new preview link.");
  }

  /** Ties a token to this use and this restaurant. */
  private static String context() {
    return "site-preview:%s".formatted(TenantContext.require());
  }

  private static String urlSafe(String base64) {
    return base64.replace('+', '-').replace('/', '_').replace("=", "");
  }

  /** What a token says. */
  private record Terms(long expiresAt, SiteLook look) {}

  /**
   * A new link.
   *
   * @param token the token the storefront sends to open the preview
   * @param expiresAt when it stops working
   */
  public record PreviewLink(String token, Instant expiresAt) {

    /** Leaves the token out, which opens the draft. */
    @Override
    public String toString() {
      return "PreviewLink[expiresAt=%s]".formatted(expiresAt);
    }
  }

  /**
   * What a link shows.
   *
   * @param look the look
   * @param content the content, with only the sections that are switched on
   * @param htmlBlocks the HTML blocks those sections show
   */
  public record Preview(SiteLook look, SiteContent content, List<SiteHtmlBlock> htmlBlocks) {}
}
