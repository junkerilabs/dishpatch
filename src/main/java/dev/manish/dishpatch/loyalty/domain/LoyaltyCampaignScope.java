package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * One limit on a campaign: a location it runs at, or an item an item-bonus campaign pays for.
 * Created and removed only through {@link LoyaltyCampaign}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_campaign_scopes")
public class LoyaltyCampaignScope extends TenantOwnedEntity {

  // Owns the campaign_id column for Hibernate; the domain reads scopes through the campaign.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "campaign_id", nullable = false, updatable = false)
  private LoyaltyCampaign campaign;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Kind kind;

  @Column(updatable = false)
  private UUID locationId;

  @Column(updatable = false)
  private UUID menuItemId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltyCampaignScope() {}

  private LoyaltyCampaignScope(LoyaltyCampaign campaign, Kind kind, UUID target) {
    this.campaign = campaign;
    this.kind = kind;
    this.locationId = kind == Kind.LOCATION ? target : null;
    this.menuItemId = kind == Kind.ITEM ? target : null;
  }

  /**
   * A limit of a campaign.
   *
   * @param campaign the campaign it belongs to
   * @param kind what the target is
   * @param target the location or item
   * @return the scope, not yet saved
   */
  static LoyaltyCampaignScope of(LoyaltyCampaign campaign, Kind kind, UUID target) {
    return new LoyaltyCampaignScope(campaign, kind, target);
  }

  /**
   * What the scope limits.
   *
   * @return the kind
   */
  public Kind getKind() {
    return kind;
  }

  /**
   * The location or item the scope names.
   *
   * @return the target's id
   */
  public UUID target() {
    return kind == Kind.LOCATION ? locationId : menuItemId;
  }

  /** What a scope limits. */
  public enum Kind {
    /** A location the campaign runs at. */
    LOCATION,
    /** An item an item-bonus campaign pays for. */
    ITEM
  }
}
