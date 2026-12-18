package dev.manish.dishpatch.shared.persistence;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a repository method that returns a collection without a page or limit parameter because the
 * data itself is small and capped, such as a location's opening hours.
 *
 * <p>The architecture tests reject any other such method, so every list reaching an endpoint is
 * paged. The reason says what caps the result, for the reviewer and the next reader.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface BoundedResult {

  /**
   * What keeps the result small.
   *
   * @return the reason, such as "at most seven rows, one per weekday"
   */
  String value();
}
