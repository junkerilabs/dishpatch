package dev.manish.architecturefixtures.namednative.menu.domain;

import jakarta.persistence.NamedNativeQuery;

@NamedNativeQuery(name = "MenuSection.count", query = "select count(*) from menu_sections")
public class MenuSection {}
