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
 * @param recordSeenAt when the record was last found, or null while it never was
 * @param recordMissingSince since when a record that used to be there is gone, or null; while it
 *     is, links in emails do not use the domain
 * @param verificationRecord the TXT record the tenant publishes to prove control
 * @param createdAt when it was added
 */
record TenantDomainResponse(
    UUID id,
    String domain,
    boolean verified,
    Instant verifiedAt,
    Instant recordSeenAt,
    Instant recordMissingSince,
    VerificationRecord verificationRecord,
    Instant createdAt) {

  static TenantDomainResponse of(TenantDomain domain) {
    Instant verifiedAt = domain.getVerifiedAt().orElse(null);
    return new TenantDomainResponse(
        domain.getId(),
        domain.getDomain(),
        verifiedAt != null,
        verifiedAt,
        domain.getRecordSeenAt().orElse(null),
        domain.getRecordMissingSince().orElse(null),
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
