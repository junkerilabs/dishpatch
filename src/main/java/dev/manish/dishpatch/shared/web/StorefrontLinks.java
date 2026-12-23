package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.net.URI;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Points an email's link at the restaurant's own storefront (KAN-297), such as an account or guest
 * order link. Each restaurant serves its web app on its own domain, so a link opens the configured
 * page's path on the restaurant's verified domain, over https. The configured URL stays as it is
 * for a restaurant with no verified domain yet, and outside a tenant.
 */
@Component
public final class StorefrontLinks {

  private static final String HTTPS = "https";

  private final StorefrontHosts storefronts;

  /**
   * Creates the link builder.
   *
   * @param storefronts the restaurants' verified storefront hosts
   */
  public StorefrontLinks(StorefrontHosts storefronts) {
    this.storefronts = Objects.requireNonNull(storefronts, "storefronts");
  }

  /**
   * The page a link opens for the current tenant.
   *
   * @param configured the page from configuration, such as {@code PASSWORD_RESET_URL}
   * @return the same path and query on the tenant's verified domain, or the configured page
   */
  public URI page(URI configured) {
    return TenantContext.current()
        .flatMap(storefronts::primaryHost)
        .map(host ->
            UriComponentsBuilder.fromUri(configured)
                .scheme(HTTPS)
                .host(host)
                .port(-1)
                .build()
                .toUri())
        .orElse(configured);
  }
}
