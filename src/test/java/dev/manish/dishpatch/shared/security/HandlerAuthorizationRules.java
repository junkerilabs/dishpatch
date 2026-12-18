package dev.manish.dishpatch.shared.security;

import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

/**
 * Finds the application's handlers that state no authorization rule, or state one that method
 * security cannot enforce because the method is final and its proxy cannot override it.
 */
final class HandlerAuthorizationRules {

  /** The annotations that count as a rule, on the method or on its class. */
  static final List<Class<? extends Annotation>> RULES =
      List.of(PreAuthorize.class, RolesAllowed.class, PermitAll.class, DenyAll.class);

  private static final String APPLICATION_PACKAGE = "dev.manish.dishpatch.";

  private HandlerAuthorizationRules() {}

  /**
   * Lists the application handlers without an enforced rule, as {@code Class.method [paths]}. A
   * final handler method counts as having none, since the method security proxy cannot advise it,
   * so any annotation on it would be ignored and the handler left open. Handlers from libraries,
   * such as the API docs, are left out: their paths have URL rules of their own.
   *
   * @param handlers every handler Spring MVC knows, from {@code RequestMappingHandlerMapping}
   * @return one entry per handler without an enforced rule; empty when every handler has one
   */
  static List<String> missingRules(Map<RequestMappingInfo, HandlerMethod> handlers) {
    return handlers.entrySet().stream()
        .filter(entry -> isApplicationHandler(entry.getValue()))
        .filter(entry -> !isGuarded(entry.getValue()))
        .map(entry ->
            entry.getValue().getBeanType().getSimpleName()
                + "."
                + entry.getValue().getMethod().getName()
                + " "
                + entry.getKey().getPatternValues())
        .sorted()
        .toList();
  }

  /**
   * Whether the handler belongs to this application rather than a library.
   *
   * @param handler the handler
   * @return true for a handler declared in the application's package
   */
  private static boolean isApplicationHandler(HandlerMethod handler) {
    return handler.getBeanType().getName().startsWith(APPLICATION_PACKAGE);
  }

  /**
   * Whether method security enforces a rule on the handler: one is stated, and the method is not
   * final, so the proxy can override it.
   *
   * @param handler the handler
   * @return true when the handler is guarded
   */
  private static boolean isGuarded(HandlerMethod handler) {
    return hasRule(handler) && !Modifier.isFinal(handler.getMethod().getModifiers());
  }

  /**
   * Whether the handler's method or class carries one of the rule annotations.
   *
   * @param handler the handler
   * @return true when a rule is stated
   */
  private static boolean hasRule(HandlerMethod handler) {
    return hasAnyRule(handler.getMethod()) || hasAnyRule(handler.getBeanType());
  }

  /**
   * Whether the element carries a rule annotation, directly or through a meta-annotation.
   *
   * @param element a method or class
   * @return true when a rule annotation is present
   */
  private static boolean hasAnyRule(AnnotatedElement element) {
    return RULES.stream().anyMatch(rule -> AnnotatedElementUtils.hasAnnotation(element, rule));
  }
}
