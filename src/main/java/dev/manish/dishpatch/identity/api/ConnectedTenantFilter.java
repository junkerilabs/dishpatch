package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.shared.security.ConnectedProgram;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Binds the restaurant an outside program's token names for the rest of the request (KAN-396). It
 * reads no header and no host, so a program can't ask about another restaurant than its own.
 */
final class ConnectedTenantFilter extends OncePerRequestFilter {

  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (!(SecurityContextHolder.getContext().getAuthentication().getPrincipal()
        instanceof ConnectedProgram program)) {
      throw new IllegalStateException("Only a connected program gets this far");
    }
    request.setAttribute(TenantContext.REQUEST_ATTRIBUTE, program.tenantId());
    try (TenantContext.Scope scope = TenantContext.open(program.tenantId())) {
      chain.doFilter(request, response);
    }
  }
}
