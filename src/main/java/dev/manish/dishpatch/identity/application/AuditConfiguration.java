package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.AuditEntryRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the security audit log (KAN-176). */
@Configuration(proxyBeanMethods = false)
class AuditConfiguration {

  /**
   * Writes audit entries from published events.
   *
   * @param entries the audit table
   * @return the event listener
   */
  @Bean
  AuditRecorder auditRecorder(AuditEntryRepository entries) {
    return new AuditRecorder(entries);
  }

  /**
   * Reads audit entries for admins.
   *
   * @param entries the audit table
   * @return the reader
   */
  @Bean
  AuditLog auditLog(AuditEntryRepository entries) {
    return new AuditLog(entries);
  }
}
