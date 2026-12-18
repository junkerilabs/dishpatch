package dev.manish.architecturefixtures.nativeentitymanager.menu.infrastructure;

import jakarta.persistence.EntityManager;

public class MenuCounts {

  private final EntityManager entityManager;

  public MenuCounts(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  public Object sections() {
    return entityManager.createNativeQuery("select count(*) from menu_sections").getSingleResult();
  }
}
