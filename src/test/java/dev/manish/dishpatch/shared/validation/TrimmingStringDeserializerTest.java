package dev.manish.dishpatch.shared.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class TrimmingStringDeserializerTest {

  private final JsonMapper mapper =
      JsonMapper.builder()
          .addModule(new RequestInputConfiguration().trimmingStringModule())
          .build();

  record Note(String title, List<String> tags, @KeepWhitespace String passphrase, String missing) {}

  @Test
  void read_stripsSurroundingWhitespaceOnly() {
    Note note =
        mapper.readValue(
            """
            {"title": " \\t Fish <&> chips \\n", "tags": [" a ", "b"], "passphrase": " p w ",
             "missing": null}
            """,
            Note.class);

    assertThat(note.title()).isEqualTo("Fish <&> chips");
    assertThat(note.tags()).containsExactly("a", "b");
    assertThat(note.passphrase()).isEqualTo(" p w ");
    assertThat(note.missing()).isNull();
  }

  @Test
  void read_onlyWhitespace_becomesEmpty() {
    Note note = mapper.readValue("{\"title\": \"   \"}", Note.class);

    assertThat(note.title()).isEmpty();
  }

  @Test
  void read_rootValuesAndMapValues_areTrimmed() {
    assertThat(mapper.readValue("\"  root  \"", String.class)).isEqualTo("root");
    assertThat(mapper.readValue("{\"k\": \" v \"}", new TypeReference<Map<String, String>>() {}))
        .containsEntry("k", "v");
  }
}
