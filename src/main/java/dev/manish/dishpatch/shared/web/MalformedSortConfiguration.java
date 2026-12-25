package dev.manish.dishpatch.shared.web;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.data.autoconfigure.web.DataWebProperties;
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
import org.springframework.web.util.UriUtils;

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
 * <p>This puts a thin wrapper in front of Spring Data's own page and sort resolvers. It tries that
 * same second decoding on each {@code sort} value first, and refuses the request only when that
 * fails, so any other error from Spring Data's resolvers stays what it was. It changes nothing for
 * a sort Spring Data can read; {@link SortAllowlist} still decides which properties each endpoint
 * accepts.
 */
// Spring Data's resolvers exist only in the web application, not when it runs as a command.
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class MalformedSortConfiguration implements WebMvcConfigurer {

  private final PageableHandlerMethodArgumentResolver pageableResolver;
  private final SortHandlerMethodArgumentResolver sortResolver;
  private final String sortParameter;

  MalformedSortConfiguration(
      PageableHandlerMethodArgumentResolver pageableResolver,
      SortHandlerMethodArgumentResolver sortResolver,
      DataWebProperties properties) {
    this.pageableResolver = pageableResolver;
    this.sortResolver = sortResolver;
    this.sortParameter = properties.getSort().getSortParameter();
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    // First in the list, whichever configurer runs first, so the wrappers are asked before
    // Spring Data's own resolvers, which they delegate to.
    resolvers.add(0, new MalformedSortAsBadRequest(sortResolver, sortParameter));
    resolvers.add(0, new MalformedSortAsBadRequest(pageableResolver, sortParameter));
  }

  /** Refuses a sort value Spring Data can't decode, then delegates to one of its resolvers. */
  static final class MalformedSortAsBadRequest implements HandlerMethodArgumentResolver {

    private final HandlerMethodArgumentResolver delegate;
    private final String sortParameter;

    MalformedSortAsBadRequest(HandlerMethodArgumentResolver delegate, String sortParameter) {
      this.delegate = delegate;
      this.sortParameter = sortParameter;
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
      String[] sorts = webRequest.getParameterValues(sortParameter);
      if (sorts != null) {
        for (String sort : sorts) {
          requireDecodable(sort);
        }
      }
      return delegate.resolveArgument(parameter, mavContainer, webRequest, binderFactory);
    }

    /** The same decoding Spring Data's sort resolver applies to each value. */
    private static void requireDecodable(String sort) {
      try {
        UriUtils.decode(sort, StandardCharsets.UTF_8);
      } catch (IllegalArgumentException notDecodable) {
        // Neither the value nor the decoder's message, which quotes it, goes into the answer.
        throw new ResponseStatusException(
            HttpStatus.BAD_REQUEST,
            "The sort parameter must be a property name, optionally followed by ,asc or ,desc");
      }
    }
  }
}
