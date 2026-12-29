package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * What one owner or manager lets one outside program do in their restaurant (KAN-372). Deleting it
 * takes that back.
 */
@Entity
@Table(name = "program_connections")
public class ProgramConnection extends TenantOwnedEntity {

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false, updatable = false)
  private User person;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "program_id", nullable = false, updatable = false)
  private OutsideProgram program;

  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(nullable = false)
  private List<String> scopes = new ArrayList<>();

  @Column(nullable = false)
  private Instant approvedAt;

  /** Written by the token endpoint's own SQL. */
  @Column(insertable = false, updatable = false)
  private Instant lastUsedAt; // skipcq: JAVA-E1065 read back by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected ProgramConnection() {}

  /**
   * A person's connection to a program, which allows nothing until {@link #approve}.
   *
   * @param person who lets the program in
   * @param program the program
   */
  public ProgramConnection(User person, OutsideProgram program) {
    this.person = Objects.requireNonNull(person, "person");
    this.program = Objects.requireNonNull(program, "program");
  }

  /**
   * Who let the program in, and for whom it acts.
   *
   * @return the owner or manager
   */
  public User getPerson() {
    return person;
  }

  /**
   * The program.
   *
   * @return the program
   */
  public OutsideProgram getProgram() {
    return program;
  }

  /**
   * What the program may do.
   *
   * @return the scopes
   */
  public List<ProgramScope> getScopes() {
    return ProgramScope.among(scopes);
  }

  /**
   * When the person last approved it.
   *
   * @return the time
   */
  public Instant getApprovedAt() {
    return approvedAt;
  }

  /**
   * When the program last got an access token, which one in use does every few minutes.
   *
   * @return the time, or empty when it never did
   */
  public Optional<Instant> getLastUsedAt() {
    return Optional.ofNullable(lastUsedAt);
  }

  /**
   * Allows the program exactly these things from now on, in place of what it was allowed before.
   *
   * @param allowed what it may do
   * @param when the time
   */
  public void approve(Collection<ProgramScope> allowed, Instant when) {
    scopes.clear();
    allowed.forEach(scope -> scopes.add(scope.value()));
    approvedAt = Objects.requireNonNull(when, "when");
  }
}
