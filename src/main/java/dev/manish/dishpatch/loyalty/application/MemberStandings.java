package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyMembers;
import dev.manish.dishpatch.loyalty.application.ProgramReads.Program;
import dev.manish.dishpatch.loyalty.domain.MemberListing;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads members' points and tiers for other modules, as the member list shows them. */
@Service
class MemberStandings implements LoyaltyMembers {

  private final ProgramReads reads;
  private final MemberDirectory directory;

  /**
   * Creates the service.
   *
   * @param reads loads the program, which decides whether tiers are on
   * @param directory reads the members
   */
  MemberStandings(ProgramReads reads, MemberDirectory directory) {
    this.reads = reads;
    this.directory = directory;
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, Standing> standings(Collection<UUID> userIds) {
    if (userIds.isEmpty()) {
      return Map.of();
    }
    Program program = reads.program();
    return directory.current(userIds, program.terms().tiersEnabled(), program.now()).stream()
        .collect(
            Collectors.toUnmodifiableMap(
                MemberListing::userId,
                member -> new Standing(member.balance(), Optional.ofNullable(member.tierName()))));
  }
}
