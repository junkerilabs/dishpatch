package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

/**
 * Deletes stored geocoding answers older than Google lets them be kept, across every tenant, for
 * the nightly cleanup. Plain SQL through {@link TenantJdbc#acrossTenants(String)} because the job
 * belongs to no tenant, like the expired token cleanup.
 */
@Component
public class ExpiredGeocodeRows {

  private final TenantJdbc jdbc;

  /**
   * Deletes expired geocoding rows.
   *
   * @param jdbc runs the delete
   */
  ExpiredGeocodeRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Deletes answers looked up before the cutoff, in every tenant.
   *
   * @param cutoff answers older than this are deleted
   * @return the number of rows deleted
   */
  public int deleteGeocodedBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM geocoded_addresses WHERE geocoded_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }
}
