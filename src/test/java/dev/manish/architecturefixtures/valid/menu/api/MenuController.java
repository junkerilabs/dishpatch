package dev.manish.architecturefixtures.valid.menu.api;

import dev.manish.architecturefixtures.valid.menu.application.MenuQueryService;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MenuController {
  private final MenuQueryService service;

  public MenuController(MenuQueryService service) {
    this.service = service;
  }

  public String name(String id) {
    return service.nameOf(id);
  }
}
