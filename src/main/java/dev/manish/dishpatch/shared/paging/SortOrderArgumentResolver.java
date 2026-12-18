package dev.manish.dishpatch.shared.paging;

import java.util.List;
import java.util.Set;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * Builds {@link SortOrder} handler arguments from repeatable {@code sort} query parameters, checked
 * against the parameter's {@link SortableBy} allow-list.
 *
 * <p>The raw parameter values are read, not Spring's comma-split ones, so {@code createdAt,desc}
 * stays one key.
 */
final class SortOrderArgumentResolver implements HandlerMethodArgumentResolver {

  static final String SORT = "sort";

  @Override
  public boolean supportsParameter(MethodParameter parameter) {
    return parameter.getParameterType() == SortOrder.class;
  }

  @Override
  public Object resolveArgument(
      MethodParameter parameter,
      ModelAndViewContainer mavContainer,
      NativeWebRequest webRequest,
      WebDataBinderFactory binderFactory) {
    SortableBy sortableBy = parameter.getParameterAnnotation(SortableBy.class);
    if (sortableBy == null) {
      throw new IllegalStateException(
          "SortOrder parameter of "
              + parameter.getExecutable()
              + " needs @SortableBy with the endpoint's allow-list");
    }
    String[] values = webRequest.getParameterValues(SORT);
    return SortOrder.parse(
        values == null ? List.of() : List.of(values),
        Set.of(sortableBy.value()),
        sortableBy.defaultSort());
  }
}
