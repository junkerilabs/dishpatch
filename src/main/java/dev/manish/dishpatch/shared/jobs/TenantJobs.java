package dev.manish.dishpatch.shared.jobs;

import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.support.WindowIterator;
import org.springframework.stereotype.Component;

/**
 * Runs a job's work once for every active tenant, one tenant at a time.
 *
 * <p>Each tenant's work runs with that tenant bound to {@link TenantContext}, and the binding is
 * cleared before the next tenant, so nothing leaks from one tenant to the next. A tenant whose work
 * throws is logged at {@code ERROR} and skipped; the others still run. Tenants are read in pages
 * with Spring Data's keyset scrolling, so a long list is never loaded at once.
 *
 * <p>When a tenant's work must be retried on its own, schedule one task per tenant from here with
 * {@link TenantTaskData} and {@link SideEffectRetries} instead of doing the work inline.
 */
@Component
public class TenantJobs {

  private static final Logger LOG = LoggerFactory.getLogger(TenantJobs.class);

  private final ActiveTenantIds activeTenantIds;

  /**
   * Creates the runner.
   *
   * @param activeTenantIds reads the active tenants page by page
   */
  TenantJobs(ActiveTenantIds activeTenantIds) {
    this.activeTenantIds = activeTenantIds;
  }

  /**
   * Runs work for each active tenant and logs one summary line for the job.
   *
   * @param job the job's name, for the log lines
   * @param work what to do for one tenant; the tenant is also bound to {@link TenantContext}
   * @return how many tenants succeeded and failed
   */
  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  public Summary forEachActiveTenant(String job, Consumer<UUID> work) {
    int succeeded = 0;
    int failed = 0;
    var tenants = WindowIterator.of(activeTenantIds::page).startingAt(ScrollPosition.keyset());
    while (tenants.hasNext()) {
      UUID tenantId = tenants.next();
      try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
        work.accept(tenantId);
        succeeded++;
      } catch (RuntimeException error) {
        failed++;
        LOG.atError()
            .setMessage("Tenant job failed for one tenant; continuing with the next")
            .addKeyValue("job", job)
            // The tenant scope is already closed here, so the tenant is added to the line itself.
            .addKeyValue(LogFields.TENANT_ID, tenantId)
            .setCause(error)
            .log();
      }
    }
    LOG.atInfo()
        .setMessage("Tenant job finished")
        .addKeyValue("job", job)
        .addKeyValue("succeeded", succeeded)
        .addKeyValue("failed", failed)
        .log();
    return new Summary(succeeded, failed);
  }

  /**
   * The outcome of one run over all tenants.
   *
   * @param succeeded tenants whose work finished
   * @param failed tenants whose work threw
   */
  public record Summary(int succeeded, int failed) {}
}
