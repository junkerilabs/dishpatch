package dev.manish.dishpatch.shared.persistence;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an entity that is not filtered by tenant, such as the tenants themselves.
 *
 * <p>Every other entity extends {@link TenantOwnedEntity}; the architecture tests enforce it. The
 * reason says why the rows are not one tenant's, for the reviewer and the next reader.
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface GlobalEntity {

  /**
   * Why the entity is not filtered by tenant.
   *
   * @return the reason, such as "read to find the tenant before one is known"
   */
  String value();
}
