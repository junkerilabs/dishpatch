package dev.manish.dishpatch.shared.paging;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Narrows the page sizes for one endpoint.
 *
 * <p>Put it on an {@link OffsetPageRequest} or {@link CursorPageRequest} handler parameter. The
 * endpoint's maximum can only be lower than the application-wide maximum in {@link
 * PagingProperties}; a larger value is capped to it. Without the annotation the application-wide
 * values apply.
 */
@Documented
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface PageSize {

  /**
   * The page size when the request gives none.
   *
   * @return the default page size for this endpoint
   */
  int defaultSize();

  /**
   * The largest page this endpoint returns.
   *
   * @return the maximum page size for this endpoint
   */
  int max();
}
