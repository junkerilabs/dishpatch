package dev.manish.dishpatch.shared.paging;

import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * Builds {@link OffsetPageRequest} and {@link CursorPageRequest} handler arguments from the query
 * string, applying the page size limits in one place.
 *
 * <p>A missing size uses the default; a size above the maximum is capped to it, as ADR 0012 says. A
 * value that is not a number, a negative page or a size below one is rejected with 400.
 */
final class PageRequestArgumentResolver implements HandlerMethodArgumentResolver {

  static final String PAGE = "page";
  static final String SIZE = "size";
  static final String LIMIT = "limit";
  static final String CURSOR = "cursor";

  private final PagingProperties properties;

  /**
   * Creates the resolver.
   *
   * @param properties the application-wide page sizes
   */
  PageRequestArgumentResolver(PagingProperties properties) {
    this.properties = properties;
  }

  @Override
  public boolean supportsParameter(MethodParameter parameter) {
    Class<?> type = parameter.getParameterType();
    return type == OffsetPageRequest.class || type == CursorPageRequest.class;
  }

  @Override
  public Object resolveArgument(
      MethodParameter parameter,
      ModelAndViewContainer mavContainer,
      NativeWebRequest webRequest,
      WebDataBinderFactory binderFactory) {
    Limits limits = limitsFor(parameter.getParameterAnnotation(PageSize.class));
    if (parameter.getParameterType() == OffsetPageRequest.class) {
      int page = readInt(webRequest, PAGE, 0, 0);
      int size = Math.min(readInt(webRequest, SIZE, limits.defaultSize(), 1), limits.max());
      return new OffsetPageRequest(page, size);
    }
    int limit = Math.min(readInt(webRequest, LIMIT, limits.defaultSize(), 1), limits.max());
    String cursor = singleValue(webRequest, CURSOR);
    return cursor == null
        ? CursorPageRequest.first(limit)
        : CursorPageRequest.after(Cursor.decode(cursor), limit);
  }

  /**
   * Works out the default and maximum page size for one endpoint.
   *
   * @param pageSize the endpoint's annotation, or null to use the global settings
   * @return the default size and the cap, never above the global maximum
   * @throws IllegalStateException if the annotation's values are inconsistent
   */
  private Limits limitsFor(PageSize pageSize) {
    if (pageSize == null) {
      return new Limits(properties.defaultSize(), properties.maxSize());
    }
    if (pageSize.defaultSize() < 1 || pageSize.max() < pageSize.defaultSize()) {
      throw new IllegalStateException(
          "@PageSize needs 1 <= defaultSize <= max, got "
              + pageSize.defaultSize()
              + " and "
              + pageSize.max());
    }
    int max = Math.min(pageSize.max(), properties.maxSize());
    return new Limits(Math.min(pageSize.defaultSize(), max), max);
  }

  /**
   * Reads an optional whole-number query parameter.
   *
   * @param request the current request
   * @param name the parameter name
   * @param fallback the value when the parameter is absent
   * @param minimum the smallest value accepted
   * @return the parsed value, or the fallback
   * @throws InvalidPageRequestException if the value is repeated, not a number or too small
   */
  private static int readInt(NativeWebRequest request, String name, int fallback, int minimum) {
    String value = singleValue(request, name);
    if (value == null) {
      return fallback;
    }
    int parsed;
    try {
      parsed = Integer.parseInt(value.strip());
    } catch (NumberFormatException e) {
      throw new InvalidPageRequestException(name, "must be a whole number");
    }
    if (parsed < minimum) {
      throw new InvalidPageRequestException(name, "must be at least " + minimum);
    }
    return parsed;
  }

  /**
   * Reads a query parameter that may appear at most once.
   *
   * @param request the current request
   * @param name the parameter name
   * @return the value, or null when absent
   * @throws InvalidPageRequestException if the parameter is repeated
   */
  private static String singleValue(NativeWebRequest request, String name) {
    String[] values = request.getParameterValues(name);
    if (values == null || values.length == 0) {
      return null;
    }
    if (values.length > 1) {
      throw new InvalidPageRequestException(name, "must be given once");
    }
    return values[0];
  }

  /**
   * Page size limits for one endpoint.
   *
   * @param defaultSize the size used when the request gives none
   * @param max the largest size accepted; larger requests are capped to it
   */
  private record Limits(int defaultSize, int max) {}
}
