package dev.manish.dishpatch.shared.cache;

import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.lang.reflect.Method;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.cache.interceptor.SimpleKey;

/**
 * Builds cache keys from the bound tenant and the method's arguments, so one tenant's cached data
 * is never served to another, even when two tenants ask with the same arguments. Calling a method
 * cached with it while no tenant is bound throws, as any tenant-owned read does.
 */
public final class TenantKeyGenerator implements KeyGenerator {

  /** The bean name to put in {@code @Cacheable(keyGenerator = ...)}. */
  public static final String NAME = "tenantKeyGenerator";

  @Override
  public Object generate(Object target, Method method, Object... params) {
    return new SimpleKey(TenantContext.require(), method.getName(), new SimpleKey(params));
  }
}
