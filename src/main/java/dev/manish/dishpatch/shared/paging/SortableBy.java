package dev.manish.dishpatch.shared.paging;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The sort allow-list for one endpoint, required on every {@link SortOrder} handler parameter.
 *
 * <p>List only properties backed by an index that matches the sort, so a client cannot make the
 * database sort a whole table. The id is added as the last sort key automatically, so it need not
 * be listed.
 */
@Documented
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface SortableBy {

  /**
   * The properties a client may sort by.
   *
   * @return the allowed property names
   */
  String[] value();

  /**
   * The sort when the request gives none, in the query parameter form, such as {@code
   * "createdAt,desc"}. Several keys are separated by semicolons. Empty means sort by id.
   *
   * @return the default sort
   */
  String defaultSort() default "";
}
