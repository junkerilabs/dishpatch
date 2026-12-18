package dev.manish.architecturefixtures.responsestatus.menu.domain;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.NOT_FOUND)
public class MenuItemMissingException extends IllegalStateException {
  private static final long serialVersionUID = 1L;
}
