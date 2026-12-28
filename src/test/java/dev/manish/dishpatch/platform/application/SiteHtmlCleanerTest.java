package dev.manish.dishpatch.platform.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What stays in an HTML block and what goes (KAN-345). */
class SiteHtmlCleanerTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<h2 class=\"big\" style=\"color: red\">Join our list</h2>",
        "<style>.big { color: red; }</style><p class=\"big\">Hello</p>",
        "<section id=\"news\"><p>One</p><hr><p>Two</p></section>",
        "<a href=\"/menu\">Menu</a> <a href=\"#news\">News</a> <a href=\"tel:911\">Call</a>",
        "<img src=\"https://cdn.example.com/a.jpg\" alt=\"Momo\" loading=\"lazy\">",
        "<table><tbody><tr><td>Mon</td><td>Closed</td></tr></tbody></table>"
      })
  void clean_markupAndStyles_stay(String html) {
    assertThat(SiteHtmlCleaner.clean(html).html()).isEqualTo(html);
  }

  @Test
  void clean_embeddedFrame_staysAndNamesItsOrigin() {
    SiteHtmlCleaner.Cleaned cleaned =
        SiteHtmlCleaner.clean(
            """
            <iframe src="https://WWW.YouTube.com/embed/x?a=1" width="560" height="315"></iframe>
            <iframe src="https://www.youtube.com/embed/y"></iframe>
            <iframe src="https://forms.example.com:8443/list"></iframe>
            <iframe src="/menu"></iframe>
            """);

    assertThat(cleaned.html()).contains("embed/x?a=1", "width=\"560\"");
    assertThat(cleaned.frameSources())
        .containsExactly("https://forms.example.com:8443", "https://www.youtube.com");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<script>alert(1)</script>",
        "<script src=\"https://evil.example/x.js\"></script>",
        "<form action=\"https://evil.example\"><input name=\"card\"><button>Pay</button></form>",
        "<img src=\"x\" onerror=\"alert(1)\">",
        "<p ONCLICK=\"alert(1)\">Hi</p>",
        "<a href=\"javascript:alert(1)\">Hi</a>",
        "<a href=\" java\nscript:alert(1)\">Hi</a>",
        "<iframe src=\"javascript:alert(1)\"></iframe>",
        "<iframe src=\"http://plain.example\"></iframe>",
        "<iframe src=\"data:text/html,<script>alert(1)</script>\"></iframe>",
        "<iframe srcdoc=\"<script>alert(1)</script>\"></iframe>",
        "<svg onload=\"alert(1)\"><script>alert(1)</script></svg>",
        "<svg><style><a title=\"</style><img src=x onerror=alert(1)>\"></a></style></svg>",
        "<math><mtext><table><mglyph><style><img src=x onerror=alert(1)></style></table></math>",
        "<noscript><p title=\"</noscript><img src=x onerror=alert(1)>\"></noscript>",
        "<style><!--</style><img src=x onerror=alert(1)>--></style>",
        "<object data=\"https://evil.example\"></object><embed src=\"https://evil.example\">",
        "<base href=\"https://evil.example\"><meta http-equiv=\"refresh\" content=\"0\">",
        "<link rel=\"stylesheet\" href=\"https://evil.example/x.css\">"
      })
  void clean_whatCouldRunOrSend_goes(String html) {
    Document shown = Jsoup.parseBodyFragment(SiteHtmlCleaner.clean(html).html());

    assertThat(
            shown.select(
                "script, form, input, button, object, embed, base, meta, link, svg, math,"
                    + " noscript, [srcdoc], [^on]"))
        .isEmpty();
    assertThat(shown.select("[href], [src]"))
        .allSatisfy(element ->
            assertThat(element.attr("href") + element.attr("src"))
                .doesNotStartWith("http:")
                .doesNotStartWith("data:")
                .doesNotContainIgnoringCase("script:"));
  }

  @Test
  void clean_onlyWhatIsRemoved_isBlank() {
    assertThat(SiteHtmlCleaner.clean("<script>alert(1)</script>").html()).isBlank();
  }
}
