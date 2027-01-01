package dev.manish.dishpatch.identity;

import dev.manish.dishpatch.shared.security.DeviceKind;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The programs paired to the current tenant's locations, which nobody works at (KAN-433): the one
 * beside a till that is not ours, and the one that reads order emails.
 */
public interface PairedPrograms {

  /**
   * The programs paired now.
   *
   * @return at most one of each kind for a location
   */
  List<PairedProgram> all();

  /**
   * From when on a location's orders are for the till that is not ours. A program that is paired
   * again within a day goes on from where the one before it was unpaired, so the orders in between
   * are not forgotten.
   *
   * @param locationId the location
   * @return the time, or empty when no program is paired there that passes orders on
   */
  Optional<Instant> linkedSince(UUID locationId);

  /**
   * Notes that the owners were told that a program stopped.
   *
   * @param programId the program
   * @param at when
   */
  void warned(UUID programId, Instant at);

  /**
   * A paired program.
   *
   * @param id its device id
   * @param locationId its location
   * @param name what the restaurant calls it
   * @param kind what it does
   * @param heardAt when it last said that it is running, or when it was paired if it never did
   * @param problem what it says keeps it from working
   * @param warnedAt when the owners were last told that it stopped
   */
  record PairedProgram(
      UUID id,
      UUID locationId,
      String name,
      DeviceKind kind,
      Instant heardAt,
      Optional<Problem> problem,
      Optional<Instant> warnedAt) {}

  /**
   * What keeps a program from working.
   *
   * @param text in the program's words
   * @param since when it first said so
   */
  record Problem(String text, Instant since) {}
}
