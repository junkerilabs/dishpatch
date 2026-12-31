package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.mcp.ToolCallLog.Outcome;
import dev.manish.dishpatch.shared.mcp.ToolCallLog.ToolCall;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Something an outside program asked for in a person's name (KAN-399), at the row's creation time.
 * It outlives the connection, so an owner can look at it after they took the access back.
 */
@Entity
@Table(name = "program_calls")
public class ProgramCall extends TenantOwnedEntity {

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false, updatable = false)
  private User person;

  @Column(nullable = false, updatable = false)
  private UUID connectionId;

  @Column(nullable = false, updatable = false)
  private String programName;

  @Column(nullable = false, updatable = false)
  private String tool;

  @Column(nullable = false, updatable = false)
  private String title;

  @Column(updatable = false)
  private String locationName;

  @Column(updatable = false)
  private LocalDate periodStart;

  @Column(updatable = false)
  private LocalDate periodEnd;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Outcome outcome;

  /** For Hibernate, which creates instances when it loads rows. */
  protected ProgramCall() {}

  /**
   * A call that was just made.
   *
   * @param connection the program, and whom it asked for
   * @param call what it asked for
   */
  public ProgramCall(ProgramConnection connection, ToolCall call) {
    this.person = connection.getPerson();
    this.connectionId = connection.getId();
    this.programName = connection.getProgram().getName();
    this.tool = call.tool();
    this.title = call.title();
    this.locationName = call.location();
    this.periodStart = call.from();
    this.periodEnd = call.to();
    this.outcome = call.outcome();
  }

  /**
   * For whom the program asked.
   *
   * @return the owner or manager who let it in
   */
  public User getPerson() {
    return person;
  }

  /**
   * The connection it used, which may be gone.
   *
   * @return the connection's id
   */
  public UUID getConnectionId() {
    return connectionId;
  }

  /**
   * What the program called itself at the time.
   *
   * @return the name, which nobody checked
   */
  public String getProgramName() {
    return programName;
  }

  /**
   * What it used.
   *
   * @return the tool's name
   */
  public String getTool() {
    return tool;
  }

  /**
   * What that is called for people.
   *
   * @return the tool's title
   */
  public String getTitle() {
    return title;
  }

  /**
   * The one location it asked about.
   *
   * @return the name, or empty for every location the person may see
   */
  public Optional<String> getLocationName() {
    return Optional.ofNullable(locationName);
  }

  /**
   * The first day it asked for.
   *
   * @return the day, or empty when it named none
   */
  public Optional<LocalDate> getPeriodStart() {
    return Optional.ofNullable(periodStart);
  }

  /**
   * The last day it asked for.
   *
   * @return the day, or empty when it named none
   */
  public Optional<LocalDate> getPeriodEnd() {
    return Optional.ofNullable(periodEnd);
  }

  /**
   * How it ended.
   *
   * @return whether it got an answer
   */
  public Outcome getOutcome() {
    return outcome;
  }
}
