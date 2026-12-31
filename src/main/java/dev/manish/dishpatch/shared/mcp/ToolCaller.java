package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.security.ConnectedProgram;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Whom a tool answers. A tool asks here and hands the person to the same application service as the
 * admin's own controller, so the limits on what they see are the same.
 */
@Component
public class ToolCaller {

  private final ManagedLocations managedLocations;

  /**
   * Creates the lookup.
   *
   * @param managedLocations reads a manager's locations
   */
  ToolCaller(ManagedLocations managedLocations) {
    this.managedLocations = managedLocations;
  }

  /**
   * The person who let the calling assistant in.
   *
   * @return the owner or manager, with the locations they may read now
   */
  public StaffMember person() {
    return program().person(managedLocations);
  }

  /**
   * The assistant that calls.
   *
   * @return the connected program
   * @throws IllegalStateException when anything else calls a tool
   */
  static ConnectedProgram program() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (caller != null && caller.getPrincipal() instanceof ConnectedProgram program) {
      return program;
    }
    throw new IllegalStateException("Only a connected program may call a tool");
  }
}
