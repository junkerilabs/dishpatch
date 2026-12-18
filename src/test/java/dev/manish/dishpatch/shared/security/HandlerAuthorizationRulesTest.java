package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.annotation.security.PermitAll;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

class HandlerAuthorizationRulesTest {

  @Test
  void missingRules_handlerWithoutRule_isListed() throws NoSuchMethodException {
    Map<RequestMappingInfo, HandlerMethod> handlers = new LinkedHashMap<>();
    handlers.put(path("/api/v1/open"), handler(new Unguarded(), "open"));
    handlers.put(path("/api/v1/staff"), handler(new Unguarded(), "staff"));

    assertThat(HandlerAuthorizationRules.missingRules(handlers))
        .containsExactly("Unguarded.open [/api/v1/open]");
  }

  @Test
  void missingRules_ruleOnTheClass_coversEveryMethod() throws NoSuchMethodException {
    Map<RequestMappingInfo, HandlerMethod> handlers =
        Map.of(path("/api/v1/menu"), handler(new PublicController(), "menu"));

    assertThat(HandlerAuthorizationRules.missingRules(handlers)).isEmpty();
  }

  @Test
  void missingRules_finalMethodWithRule_isListed() throws NoSuchMethodException {
    Map<RequestMappingInfo, HandlerMethod> handlers =
        Map.of(path("/api/v1/locked"), handler(new FinalHandler(), "locked"));

    assertThat(HandlerAuthorizationRules.missingRules(handlers))
        .containsExactly("FinalHandler.locked [/api/v1/locked]");
  }

  @Test
  void missingRules_libraryHandler_isLeftOut() throws NoSuchMethodException {
    Map<RequestMappingInfo, HandlerMethod> handlers =
        Map.of(path("/library"), new HandlerMethod(new Object(), "toString"));

    assertThat(HandlerAuthorizationRules.missingRules(handlers)).isEmpty();
  }

  private static RequestMappingInfo path(String path) {
    return RequestMappingInfo.paths(path).build();
  }

  private static HandlerMethod handler(Object bean, String name) throws NoSuchMethodException {
    Method method = bean.getClass().getDeclaredMethod(name);
    return new HandlerMethod(bean, method);
  }

  static class Unguarded {
    String open() {
      return "open";
    }

    @PreAuthorize("hasRole('STAFF')")
    String staff() {
      return "staff";
    }
  }

  static class FinalHandler {
    @PreAuthorize("hasRole('STAFF')")
    final String locked() {
      return "locked";
    }
  }

  @PermitAll
  static class PublicController {
    String menu() {
      return "menu";
    }
  }
}
