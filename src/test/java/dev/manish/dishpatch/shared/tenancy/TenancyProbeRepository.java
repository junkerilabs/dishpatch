package dev.manish.dishpatch.shared.tenancy;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Test-only repository for {@link TenancyProbe}. */
public interface TenancyProbeRepository extends Repository<TenancyProbe, UUID> {

  TenancyProbe save(TenancyProbe probe);

  Optional<TenancyProbe> findById(UUID id);

  long count();
}
