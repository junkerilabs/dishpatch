package dev.manish.dishpatch.shared.web;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.data.web.SortHandlerMethodArgumentResolver;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Answers a {@code sort} value that Spring Data can't read with 400 instead of 500.
 *
 * <p>Spring Data's sort resolver URL-decodes each {@code sort} value a second time, after the
 * servlet container has already decoded it, and that second decoding throws {@link
 * IllegalArgumentException} on a {@code %} not followed by two hex digits. No property name holds a
 * {@code %}, so such a value can only be a malformed request, but the exception reached the global
 * handler as an unexpected error. The security scan on staging found it with values like {@code
 * zj<%=4841*8391%>zj} (KAN-335).
 *
 * <p>This puts a thin wrapper in front of Spring Data's own page and sort resolvers. It changes
 * nothing for a sort Spring Data can read; {@link SortAllowlist} still decides which properties
 * each endpoint accepts.
 */
@Configuration(proxyBeanMethods = false)
class MalformedSortConfiguration implements WebMvcConfigurer {

  private final PageableHandlerMethodArgumentResolver pageableResolver;
  private final SortHandlerMethodArgumentResolver sortResolver;

  MalformedSortConfiguration(
      PageableHandlerMethodArgumentResolver pageableResolver,
      SortHandlerMethodArgumentResolver sortResolver) {
    this.pageableResolver = pageableResolver;
    this.sortResolver = sortResolver;
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    // First in the list, whichever configurer runs first, so the wrappers are asked before
    // Spring Data's own resolvers, which they delegate to.
    resolvers.add(0, new MalformedSortAsBadRequest(sortResolver));
    resolvers.add(0, new MalformedSortAsBadRequest(pageableResolver));
  }

  /** Delegates to one of Spring Data's resolvers and turns its decoding failure into a 400. */
  static final class MalformedSortAsBadRequest implements HandlerMethodArgumentResolver {

    private final HandlerMethodArgumentResolver delegate;

    MalformedSortAsBadRequest(HandlerMethodArgumentResolver delegate) {
      this.delegate = delegate;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
      return delegate.supportsParameter(parameter);
    }

    @Override
    public Object resolveArgument(
        MethodParameter parameter,
        ModelAndViewContainer mavContainer,
        NativeWebRequest webRequest,
        WebDataBinderFactory binderFactory)
        throws Exception {
      try {
        return delegate.resolveArgument(parameter, mavContainer, webRequest, binderFactory);
      } catch (IllegalArgumentException malformed) {
        // Neither the value nor the decoder's message, which quotes it, goes into the answer.
        throw new ResponseStatusException(
            HttpStatus.BAD_REQUEST,
            "The sort parameter must be a property name, optionally followed by ,asc or ,desc");
      }
    }
  }
}
