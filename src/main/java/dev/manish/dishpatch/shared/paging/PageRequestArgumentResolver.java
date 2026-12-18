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

  private record Limits(int defaultSize, int max) {}
}
