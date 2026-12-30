package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.ConnectedPrograms;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.ConnectedProgram;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

/**
 * Turns an outside program's verified token into the program and the person it acts for (KAN-396).
 * The token names no role: the person's own is read on each call, so a change of it counts at once.
 */
final class ConnectedProgramConverter implements Converter<Jwt, AbstractAuthenticationToken> {

  private final JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
  private final ConnectedPrograms connected;
  private final TenantDirectory tenants;

  ConnectedProgramConverter(ConnectedPrograms connected, TenantDirectory tenants) {
    this.connected = connected;
    this.tenants = tenants;
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt token) {
    ConnectedProgram program =
        find(token).orElseThrow(() -> new InvalidBearerTokenException("The access was taken back"));
    Collection<GrantedAuthority> authorities = new ArrayList<>(scopes.convert(token));
    Role role = program.byOwner() ? Role.OWNER : Role.MANAGER;
    authorities.add(new SimpleGrantedAuthority("ROLE_" + role.name()));
    return new JwtAuthenticationToken(token, program, authorities);
  }

  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private Optional<ConnectedProgram> find(Jwt token) {
    UUID tenantId = UUID.fromString(token.getClaimAsString(AccessTokenIssuer.TENANT_CLAIM));
    if (!tenants.isServed(tenantId)) {
      return Optional.empty();
    }
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return connected.find(
          UUID.fromString(token.getClaimAsString(AccessTokenIssuer.ACCESS_SESSION_CLAIM)),
          UUID.fromString(token.getSubject()),
          token.getClaimAsString(AccessTokenIssuer.CLIENT_CLAIM));
    }
  }
}
