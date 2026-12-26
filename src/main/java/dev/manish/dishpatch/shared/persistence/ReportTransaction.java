package dev.manish.dishpatch.shared.persistence;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.transaction.annotation.Transactional;

/**
 * A read-only transaction for a report or an export, which may run on the read replica (KAN-184).
 *
 * <p>With a replica configured, a transaction that starts here reads from it while it keeps up with
 * the primary, so its figures can be a few seconds old. Anything a person expects to see right
 * after changing it, such as an order or a setting, keeps {@code @Transactional(readOnly = true)},
 * which always reads the primary. Without a replica the two are the same. A method called inside a
 * transaction that is already open joins it, wherever that one runs.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Transactional(readOnly = true)
public @interface ReportTransaction {}
