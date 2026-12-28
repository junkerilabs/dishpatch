package dev.manish.dishpatch.platform.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A custom script on a restaurant's website, such as an ad pixel (KAN-346). Only platform operators
 * keep them. {@link Page} lists the only pages one may load on: checkout, payment, sign-in,
 * account, order and admin pages are not on it, so no script can be set to load there.
 *
 * @param id its id
 * @param name what operators and the owner know it by
 * @param purpose what it is for, as the owner reads it
 * @param code the HTML its provider gives, such as a {@code <script>} element
 * @param orderCode a second piece of code for a placed order, which the storefront runs in a sealed
 *     frame, or {@code null} for none
 * @param placement where in the page it loads
 * @param pages the pages it loads on
 * @param extraSources the addresses it loads from or sends to that its code does not show
 * @param sources every origin the site's content security policy has to allow for it: those in its
 *     code and the extra ones
 * @param enabled whether it is on
 * @param changedAt when it was last saved or switched off
 * @param changedBy the operator who did
 */
public record SiteScript(
    UUID id,
    String name,
    String purpose,
    String code,
    String orderCode,
    Placement placement,
    List<Page> pages,
    List<String> extraSources,
    List<String> sources,
    boolean enabled,
    Instant changedAt,
    UUID changedBy) {

  /** The most scripts a site has. */
  public static final int MAX_SCRIPTS = 20;

  /** Checks the parts are present. */
  public SiteScript {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(purpose, "purpose");
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(placement, "placement");
    Objects.requireNonNull(changedAt, "changedAt");
    Objects.requireNonNull(changedBy, "changedBy");
    pages = List.copyOf(pages);
    extraSources = List.copyOf(extraSources);
    sources = List.copyOf(sources);
  }

  /**
   * The same script, switched off.
   *
   * @param change who switches it off, and when
   * @return the script
   */
  SiteScript switchedOff(SiteDesign.Change change) {
    return new SiteScript(
        id,
        name,
        purpose,
        code,
        orderCode,
        placement,
        pages,
        extraSources,
        sources,
        false,
        change.at(),
        change.by());
  }

  /** Where in the page a script loads. */
  @Schema(name = "SiteScriptPlacement", enumAsRef = true)
  public enum Placement {
    /** In the page's head. */
    HEAD,
    /** At the end of its body. */
    BODY_END
  }

  /**
   * The pages a script may load on. Never add one that takes a payment, a sign-in or an account's
   * details, or whose address is the key to something, such as an order's link.
   */
  @Schema(name = "SiteScriptPage", enumAsRef = true)
  public enum Page {
    /** The home page. */
    HOME,
    /** The menu. */
    MENU,
    /** The cart, before checkout. */
    CART,
    /** The list of locations. */
    LOCATIONS,
    /** Booking a table, but not a booking's own link. */
    RESERVE,
    /** The contact form. */
    CONTACT
  }
}
