package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.identity.infrastructure.AuditEntryRepository;
import dev.manish.dishpatch.identity.infrastructure.PlatformAuditEntryRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the security audit log (KAN-176). */
@Configuration(proxyBeanMethods = false)
class AuditConfiguration {

  /**
   * Writes audit entries from published events.
   *
   * @param entries the tenants' audit table
   * @param platformEntries the platform's audit table, for operator actions outside a tenant
   * @return the event listener
   */
  @Bean
  AuditRecorder auditRecorder(
      AuditEntryRepository entries, PlatformAuditEntryRepository platformEntries) {
    return new AuditRecorder(entries, platformEntries);
  }

  /**
   * Reads audit entries for admins.
   *
   * @param entries the audit table
   * @param names the operators' names
   * @return the reader
   */
  @Bean
  AuditLog auditLog(AuditEntryRepository entries, AccountNames names) {
    return new AuditLog(entries, names);
  }
}
