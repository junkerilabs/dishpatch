package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.TenantDomain;
import java.time.Instant;
import java.util.UUID;

/**
 * A tenant's storefront domain as operators see it (KAN-158).
 *
 * @param id the domain's id
 * @param domain the host name, in lower-case ASCII
 * @param verified whether it routes requests
 * @param verifiedAt when the tenant proved control of it, or null
 * @param verificationRecord the TXT record the tenant publishes to prove control
 * @param createdAt when it was added
 */
record TenantDomainResponse(
    UUID id,
    String domain,
    boolean verified,
    Instant verifiedAt,
    VerificationRecord verificationRecord,
    Instant createdAt) {

  static TenantDomainResponse of(TenantDomain domain) {
    Instant verifiedAt = domain.getVerifiedAt().orElse(null);
    return new TenantDomainResponse(
        domain.getId(),
        domain.getDomain(),
        verifiedAt != null,
        verifiedAt,
        new VerificationRecord("TXT", domain.getRecordName(), domain.getRecordValue()),
        domain.getCreatedAt());
  }

  /**
   * The DNS record that proves control of a domain.
   *
   * @param type the record type, always {@code TXT}
   * @param name the record's name
   * @param value the record's text
   */
  record VerificationRecord(String type, String name, String value) {}
}
