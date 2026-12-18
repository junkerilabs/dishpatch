package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Every API path is open at the URL level and each handler decides with method security, so a
 * handler without a rule would be open to anyone. This fails the build for such a handler.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class HandlerAuthorizationIT {

  @Autowired
  @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping handlers;

  @Test
  void everyApplicationHandler_statesWhoMayCallIt() {
    assertThat(HandlerAuthorizationRules.missingRules(handlers.getHandlerMethods()))
        .as("Handlers need @PreAuthorize, @RolesAllowed, @PermitAll or @DenyAll")
        .isEmpty();
  }
}
