package dev.manish.architecturefixtures.valid.menu.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Entity;

@Entity
@GlobalEntity("one list of cuisines that every tenant picks from")
public class Cuisine extends AuditedEntity {}
