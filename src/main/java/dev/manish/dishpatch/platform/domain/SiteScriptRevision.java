package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A custom script exactly as an operator saved it, and why (KAN-346). The activity log points at
 * it. It is never changed or deleted.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "site_script_revisions")
public class SiteScriptRevision extends TenantOwnedEntity {

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false, updatable = false)
  private SiteScript script;

  @Column(nullable = false, updatable = false)
  private String reason;

  /** For Hibernate, which creates instances when it loads rows. */
  protected SiteScriptRevision() {}

  /**
   * Keeps a script as saved.
   *
   * @param script the script
   * @param reason why the operator saved it
   */
  public SiteScriptRevision(SiteScript script, String reason) {
    this.script = Objects.requireNonNull(script, "script");
    this.reason = Objects.requireNonNull(reason, "reason");
  }

  /**
   * The script as it was saved.
   *
   * @return the script, with who saved it and when
   */
  public SiteScript getScript() {
    return script;
  }

  /**
   * Why it was saved.
   *
   * @return the operator's reason
   */
  public String getReason() {
    return reason;
  }
}
