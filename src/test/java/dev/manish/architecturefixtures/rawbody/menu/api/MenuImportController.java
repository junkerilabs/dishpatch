package dev.manish.architecturefixtures.rawbody.menu.api;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MenuImportController {

  @PostMapping("/menus/import")
  public int importMenu(@RequestBody String json) {
    return json.length();
  }
}
