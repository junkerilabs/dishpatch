package dev.manish.dishpatch.shared.tenancy;

import java.util.Map;
import java.util.UUID;
import org.hibernate.cfg.MultiTenancySettings;
import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.stereotype.Component;

/**
 * Tells Hibernate which tenant a new session acts for: the one bound in {@link TenantContext}.
 *
 * <p>Hibernate asks once, when a session opens, and filters that session's tenant-owned entities by
 * the answer. With no tenant bound the answer is {@link #NO_TENANT}, an id no tenant has, so such a
 * session sees no tenant's rows and cannot insert any; {@link TenantRepositoryGuard} turns that
 * case into an exception before a repository is even called. No id is a Hibernate "root" tenant, so
 * nothing can read across tenants.
 */
@Component
public class TenantIdentifierResolver
    implements CurrentTenantIdentifierResolver<UUID>, HibernatePropertiesCustomizer {

  /** The session tenant when none is bound. No tenant has this id, so it matches no rows. */
  public static final UUID NO_TENANT = new UUID(0L, 0L);

  @Override
  public UUID resolveCurrentTenantIdentifier() {
    return TenantContext.current().orElse(NO_TENANT);
  }

  @Override
  public boolean validateExistingCurrentSessions() {
    return true;
  }

  @Override
  public void customize(Map<String, Object> hibernateProperties) {
    hibernateProperties.put(MultiTenancySettings.MULTI_TENANT_IDENTIFIER_RESOLVER, this);
  }
}
