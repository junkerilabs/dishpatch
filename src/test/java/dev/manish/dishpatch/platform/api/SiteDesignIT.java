package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** A restaurant's website design through the whole filter chain, against Postgres (KAN-311). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class SiteDesignIT {

  private static final String DRAFT = AdminSiteDesignController.PATH + "/draft";
  private static final String PUBLISH = AdminSiteDesignController.PATH + "/publish";
  private static final String CONTENT =
      """
      {"top": {"heading": "Fresh momos", "imageUrls": ["https://cdn.example.com/momo.jpg"]},
       "sections": [
         {"type": "STORY", "enabled": true, "text": "Since 1998"},
         {"type": "GALLERY", "enabled": false}]}
      """;
  private static final String LOOK =
      """
      {"theme": "SMOKE", "header": "MINIMAL", "top": "SILENT_VIDEO", "footer": "COLUMNS"}
      """;

  /** Shows the gallery first, then reviews, which are new, then the story. */
  private static final String ORDER =
      """
      {"sections": [
         {"from": 1, "type": "GALLERY", "enabled": true},
         {"type": "REVIEWS", "enabled": true},
         {"from": 0, "type": "STORY", "enabled": true}]}
      """;

  private static final String BLOCK =
      """
      {"name": "Newsletter", "width": "EDGE_TO_EDGE",
       "html": "<p onclick='x()'>Join us</p><script>x()</script>\
      <iframe src='https://forms.example.com/list'></iframe>"}
      """;

  /** The owner's page: the block hidden, then their story. */
  private static final String OWNERS_PAGE =
      """
      {"sections": [
         {"type": "HTML_BLOCK", "enabled": false, "blockId": "%s"},
         {"type": "STORY", "enabled": true, "text": "Since 1998"}]}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private Tenant tenant;

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("site-%s".formatted(UUID.randomUUID()), "Momo House"));
  }

  @Test
  void aRestaurantNobodyDesigned_hasSafeDefault_andVisitsAreCacheable() throws Exception {
    String etag =
        visitorsSee()
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=60, public"))
            .andExpect(header().stringValues(HttpHeaders.VARY, hasItem("X-Tenant")))
            .andExpect(jsonPath("$.look.theme").value("HIMAL"))
            .andExpect(jsonPath("$.look.header").value("CLASSIC"))
            .andExpect(jsonPath("$.look.menu").value("PHOTO_GRID"))
            .andExpect(jsonPath("$.content.sections").isEmpty())
            .andExpect(jsonPath("$.publishedAt").doesNotExist())
            .andReturn()
            .getResponse()
            .getHeader(HttpHeaders.ETAG);

    mvc.perform(
            get(SiteDesignController.PATH)
                .header("X-Tenant", tenant.getSlug())
                .header(HttpHeaders.IF_NONE_MATCH, etag))
        .andExpect(status().isNotModified());
    staff("MANAGER", get(AdminSiteDesignController.PATH))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.unpublishedChanges").value(false))
        .andExpect(jsonPath("$.lastChange").doesNotExist());
  }

  @Test
  void aDraft_staysPrivateUntilTheOwnerPublishesIt() throws Exception {
    staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"0\"").content(CONTENT))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.draft.top.heading").value("Fresh momos"))
        .andExpect(jsonPath("$.draft.sections.length()").value(2))
        .andExpect(jsonPath("$.published.top.heading").doesNotExist())
        .andExpect(jsonPath("$.unpublishedChanges").value(true));
    visitorsSee().andExpect(jsonPath("$.content.top.heading").doesNotExist());

    staff("OWNER", post(PUBLISH).header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.unpublishedChanges").value(false))
        .andExpect(jsonPath("$.publishedAt").exists());

    visitorsSee()
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.top.heading").value("Fresh momos"))
        .andExpect(jsonPath("$.content.sections.length()").value(1))
        .andExpect(jsonPath("$.content.sections[0].type").value("STORY"))
        .andExpect(jsonPath("$.publishedAt").exists());
    assertThat(auditActions()).containsExactly("SITE_DESIGN_PUBLISHED");
  }

  @Test
  void anOperatorsLook_isLiveAtOnce_audited_andLeavesTheOwnersDraftAlone() throws Exception {
    staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"0\"").content(CONTENT))
        .andExpect(status().isOk());

    operator(
            "OPERATOR_ADMIN",
            put(platform("/look")).header(HttpHeaders.IF_MATCH, "\"1\"").content(LOOK))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.unpublishedChanges").value(true))
        .andExpect(jsonPath("$.draft.top.heading").value("Fresh momos"));

    visitorsSee()
        .andExpect(jsonPath("$.look.theme").value("SMOKE"))
        .andExpect(jsonPath("$.look.footer").value("COLUMNS"))
        .andExpect(jsonPath("$.content.top.heading").doesNotExist());
    staff("MANAGER", get(AdminSiteDesignController.PATH))
        .andExpect(jsonPath("$.lastChange.byOperator").value(true))
        .andExpect(jsonPath("$.lastChange.name").doesNotExist());
    assertThat(auditActions()).containsExactly("SITE_LOOK_CHANGED");
  }

  @Test
  void theMenuPagesLayout_isTheThemesOwnUntilAnOperatorPicksOne() throws Exception {
    operator(
            "OPERATOR_ADMIN",
            put(platform("/look")).header(HttpHeaders.IF_MATCH, "\"0\"").content(LOOK))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.look.menu").value("SIDE_CATEGORIES"));

    operator(
            "OPERATOR_ADMIN",
            put(platform("/look"))
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .content(LOOK.replace("}", ", \"menu\": \"PRINTED_MENU\"}")))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.look.menu").value("PRINTED_MENU"));
    visitorsSee()
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.look.menu").value("PRINTED_MENU"));
    assertThat(lastAuditDetail()).isEqualTo("Menu page: SIDE_CATEGORIES to PRINTED_MENU");

    // A row saved before the layout was kept.
    JdbcClient.create(dataSource)
        .sql("update site_designs set menu = null where tenant_id = :tenant")
        .param("tenant", tenant.getId())
        .update();
    visitorsSee().andExpect(jsonPath("$.look.menu").value("SIDE_CATEGORIES"));
  }

  @ParameterizedTest
  @CsvSource({"TIFFIN, CARDS_WITH_CART", "DUM, SIDE_CATEGORIES", "CHOWK, PHOTO_GRID"})
  void aNewTheme_isSaved_andTheWebsiteReadsItWithItsOwnMenuPage(String theme, String menu)
      throws Exception {
    operator(
            "OPERATOR_ADMIN",
            put(platform("/look"))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(LOOK.replace("SMOKE", theme)))
        .andExpect(status().isOk())
        .andExpect(matchesContract());

    visitorsSee()
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.look.theme").value(theme))
        .andExpect(jsonPath("$.look.menu").value(menu));
  }

  @Test
  void aMenuPageLayoutThatIsNotOnTheList_isRefusedWithTheList() throws Exception {
    operator(
            "OPERATOR_ADMIN",
            put(platform("/look"))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(LOOK.replace("}", ", \"menu\": \"CAROUSEL\"}")))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.errors[0].field").value("menu"))
        .andExpect(
            jsonPath("$.errors[0].message").value(startsWith("must be one of CARDS_WITH_CART, ")));
  }

  @Test
  void anOperatorsOrder_isLiveAtOnce_audited_andPublishesNothingTheOwnerWrote() throws Exception {
    staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"0\"").content(CONTENT))
        .andExpect(status().isOk());
    staff("OWNER", post(PUBLISH).header(HttpHeaders.IF_MATCH, "\"1\"")).andExpect(status().isOk());
    staff(
            "OWNER",
            put(DRAFT)
                .header(HttpHeaders.IF_MATCH, "\"2\"")
                .content(CONTENT.replace("Since 1998", "Not ready yet")))
        .andExpect(status().isOk());

    arrange("3", ORDER)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"4\""))
        .andExpect(jsonPath("$.published.sections[0].type").value("GALLERY"))
        .andExpect(jsonPath("$.published.sections[2].text").value("Since 1998"))
        .andExpect(jsonPath("$.draft.sections[2].text").value("Not ready yet"))
        .andExpect(jsonPath("$.unpublishedChanges").value(true))
        .andExpect(jsonPath("$.lastChange.byOperator").value(true));
    visitorsSee()
        .andExpect(jsonPath("$.content.sections.length()").value(3))
        .andExpect(jsonPath("$.content.sections[0].type").value("GALLERY"))
        .andExpect(jsonPath("$.content.sections[1].type").value("REVIEWS"))
        .andExpect(jsonPath("$.content.sections[2].text").value("Since 1998"));
    assertThat(auditActions()).containsExactly("SITE_DESIGN_PUBLISHED", "SITE_SECTIONS_CHANGED");
    assertThat(lastAuditDetail())
        .isEqualTo(
            "GALLERY shown; REVIEWS added, shown;"
                + " Order: [STORY, GALLERY] to [GALLERY, REVIEWS, STORY]");

    staff("OWNER", post(PUBLISH).header(HttpHeaders.IF_MATCH, "\"4\"")).andExpect(status().isOk());
    visitorsSee()
        .andExpect(jsonPath("$.content.sections[0].type").value("GALLERY"))
        .andExpect(jsonPath("$.content.sections[2].text").value("Not ready yet"));
  }

  @Test
  void anOrderThatDoesNotFitThePublishedPage_isRefused_andChangesNothing() throws Exception {
    arrange("0", ORDER)
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("SITE_SECTIONS_MISMATCH"));
    arrange("0", "{\"sections\": [{\"from\": -1, \"type\": \"STORY\", \"enabled\": true}]}")
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.errors[0].field").value("sections[0].from"));
    operator("OPERATOR_ADMIN", put(platform("/sections")).content(ORDER))
        .andExpect(status().isPreconditionRequired())
        .andExpect(matchesContract());

    visitorsSee().andExpect(jsonPath("$.content.sections").isEmpty());
    assertThat(auditActions()).isEmpty();
  }

  @Test
  void anHtmlBlock_isCleaned_placedByAnOperator_andMovedOrHiddenByTheOwner() throws Exception {
    String block =
        id(
            operator(
                    "OPERATOR_ADMIN",
                    post(platform("/html-blocks"))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .content(BLOCK))
                .andExpect(status().isOk())
                .andExpect(matchesContract())
                .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
                .andExpect(
                    jsonPath("$.htmlBlocks[0].html")
                        .value(
                            "<p>Join us</p>"
                                + "<iframe src=\"https://forms.example.com/list\"></iframe>"))
                .andExpect(jsonPath("$.published.sections[0].type").value("HTML_BLOCK"))
                .andExpect(jsonPath("$.published.sections[0].enabled").value(false))
                .andExpect(jsonPath("$.unpublishedChanges").value(false)));
    visitorsSee()
        .andExpect(jsonPath("$.content.sections").isEmpty())
        .andExpect(jsonPath("$.htmlBlocks").isEmpty());

    arrange("1", "{\"sections\": [{\"from\": 0, \"type\": \"HTML_BLOCK\", \"enabled\": true}]}")
        .andExpect(status().isOk());
    visitorsSee()
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.sections[0].blockId").value(block))
        .andExpect(jsonPath("$.htmlBlocks[0].id").value(block))
        .andExpect(jsonPath("$.htmlBlocks[0].width").value("EDGE_TO_EDGE"))
        .andExpect(jsonPath("$.htmlBlocks[0].name").doesNotExist())
        .andExpect(jsonPath("$.htmlBlocks[0].frameSources[0]").value("https://forms.example.com"));

    staff("MANAGER", get(AdminSiteDesignController.PATH))
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.htmlBlocks[0].name").value("Newsletter"))
        .andExpect(jsonPath("$.htmlBlocks[0].html").doesNotExist());
    staff(
            "OWNER",
            put(DRAFT).header(HttpHeaders.IF_MATCH, "\"2\"").content(OWNERS_PAGE.formatted(block)))
        .andExpect(status().isOk())
        .andExpect(matchesContract());
    staff("OWNER", post(PUBLISH).header(HttpHeaders.IF_MATCH, "\"3\"")).andExpect(status().isOk());
    visitorsSee()
        .andExpect(jsonPath("$.content.sections.length()").value(1))
        .andExpect(jsonPath("$.htmlBlocks").isEmpty());
  }

  @Test
  void anHtmlBlock_isChangedLive_andRemovedFromThePageAndTheDraft() throws Exception {
    String block =
        id(
            operator(
                "OPERATOR_ADMIN",
                post(platform("/html-blocks"))
                    .header(HttpHeaders.IF_MATCH, "\"0\"")
                    .content(BLOCK)));
    arrange("1", "{\"sections\": [{\"from\": 0, \"type\": \"HTML_BLOCK\", \"enabled\": true}]}")
        .andExpect(status().isOk());

    operator(
            "OPERATOR_ADMIN",
            put(platform("/html-blocks/%s".formatted(block)))
                .header(HttpHeaders.IF_MATCH, "\"2\"")
                .content(BLOCK.replace("Join us", "Join our list")))
        .andExpect(status().isOk())
        .andExpect(matchesContract());
    visitorsSee()
        .andExpect(jsonPath("$.htmlBlocks[0].html").value(startsWith("<p>Join our list</p>")));
    assertThat(lastAuditDetail()).isEqualTo("Block: Newsletter; HTML changed");

    operator(
            "OPERATOR_ADMIN",
            delete(platform("/html-blocks/%s".formatted(block)))
                .header(HttpHeaders.IF_MATCH, "\"3\""))
        .andExpect(status().isNoContent())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"4\""));
    staff("OWNER", get(AdminSiteDesignController.PATH))
        .andExpect(jsonPath("$.htmlBlocks").isEmpty())
        .andExpect(jsonPath("$.draft.sections").isEmpty())
        .andExpect(jsonPath("$.published.sections").isEmpty());
    assertThat(auditActions())
        .containsExactly(
            "SITE_HTML_BLOCK_ADDED",
            "SITE_SECTIONS_CHANGED",
            "SITE_HTML_BLOCK_CHANGED",
            "SITE_HTML_BLOCK_REMOVED");
  }

  @Test
  void anHtmlBlock_thatCannotBeShown_orIsNotThere_orComesFromTheOwner_isRefused() throws Exception {
    operator(
            "OPERATOR_ADMIN",
            post(platform("/html-blocks"))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(
                    """
                    {"name": "Pixel", "width": "PAGE_COLUMN", "html": "<script>x()</script>"}
                    """))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("SITE_HTML_BLOCK_EMPTY"));
    String nowhere = platform("/html-blocks/%s".formatted(UUID.randomUUID()));
    operator("OPERATOR_ADMIN", put(nowhere).header(HttpHeaders.IF_MATCH, "\"0\"").content(BLOCK))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    operator("OPERATOR_ADMIN", delete(nowhere).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    staff(
            "OWNER",
            put(DRAFT)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(OWNERS_PAGE.formatted(UUID.randomUUID())))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("SITE_HTML_BLOCKS_MISMATCH"));
  }

  @Test
  void aChangeWithoutTheCurrentVersion_isRefused() throws Exception {
    staff("OWNER", put(DRAFT).content(CONTENT)).andExpect(status().isPreconditionRequired());
    staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"1\"").content(CONTENT))
        .andExpect(status().isPreconditionFailed());
    staff("OWNER", post(PUBLISH)).andExpect(status().isPreconditionRequired());
    operator("OPERATOR_ADMIN", put(platform("/look")).content(LOOK))
        .andExpect(status().isPreconditionRequired());
  }

  @Test
  void twoFirstChangesAtOnce_oneWins_andTheOtherIsToldToReadAgain() throws Exception {
    Callable<Integer> save =
        () ->
            staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"0\"").content(CONTENT))
                .andReturn()
                .getResponse()
                .getStatus();
    List<Integer> answers = new ArrayList<>();
    try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
      for (Future<Integer> answer : callers.invokeAll(List.of(save, save))) {
        answers.add(answer.get());
      }
    }

    assertThat(answers).containsOnlyOnce(200);
    // 409 when both read before either wrote, 412 when the first had already saved.
    assertThat(answers).containsAnyOf(409, 412);
  }

  @ParameterizedTest
  @CsvSource(
      quoteCharacter = '`',
      textBlock =
          """
          `{"top": {"videoUrl": "http://cdn.example.com/a.mp4"}}`, top.videoUrl
          `{"top": {"imageUrls": ["javascript:alert(1)"]}}`, top.imageUrls[0]
          `{"top": {"videoUrl": "https://cdn.example.com/a\\u0000.mp4"}}`, top.videoUrl
          `{"sections": [{"type": "STORY"}]}`, sections[0].enabled
          `{"sections": [{"type": "OFFER", "enabled": true, "items": [{"linkUrl": "//evil.example"}]}]}`, sections[0].items[0].linkUrl
          `{"sections": [{"type": "POPUP", "enabled": true}]}`, sections[0].type
          `{"theme": "SMOKE"}`, theme
          """)
  void contentThatDoesNotFit_isRefusedWithTheFieldNamed(String body, String field)
      throws Exception {
    staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"0\"").content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value(field));
  }

  @Test
  void aThemeThatIsNotOnTheList_isRefusedWithTheList_andHugeContentIsTooLarge() throws Exception {
    operator(
            "OPERATOR_ADMIN",
            put(platform("/look"))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(LOOK.replace("SMOKE", "NEON")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("theme"))
        .andExpect(jsonPath("$.errors[0].message").value(startsWith("must be one of HIMAL, ")));
    staff(
            "OWNER",
            put(DRAFT)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"top\": {\"text\": \"%s\"}}".formatted("a".repeat(200_000))))
        .andExpect(status().isContentTooLarge());
  }

  @Test
  void previewLinks_showTheDraft_orTheLookBeingTried_andNothingToAnotherRestaurant()
      throws Exception {
    staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"0\"").content(CONTENT))
        .andExpect(status().isOk());
    String draftLink =
        token(staff("MANAGER", post("%s/preview-links".formatted(AdminSiteDesignController.PATH))));
    String trialLink = token(operator("OPERATOR", post(platform("/preview-links")).content(LOOK)));
    String liveLookLink = token(operator("OPERATOR", post(platform("/preview-links"))));

    preview(tenant, draftLink)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.content.top.heading").value("Fresh momos"))
        .andExpect(jsonPath("$.look.theme").value("HIMAL"));
    preview(tenant, trialLink)
        .andExpect(jsonPath("$.look.theme").value("SMOKE"))
        .andExpect(jsonPath("$.content.top.heading").doesNotExist());
    preview(tenant, liveLookLink).andExpect(jsonPath("$.look.theme").value("HIMAL"));
    visitorsSee()
        .andExpect(jsonPath("$.look.theme").value("HIMAL"))
        .andExpect(jsonPath("$.content.top.heading").doesNotExist());
    Tenant other = tenants.save(new Tenant("site-%s".formatted(UUID.randomUUID()), "Curry House"));
    preview(other, draftLink)
        .andExpect(status().isNotFound())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("SITE_PREVIEW_EXPIRED"));
  }

  @Test
  void anotherRestaurant_neverSeesOrChangesThisOnesDraft() throws Exception {
    staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"0\"").content(CONTENT))
        .andExpect(status().isOk());
    final Tenant first = tenant;
    tenant = tenants.save(new Tenant("site-%s".formatted(UUID.randomUUID()), "Curry House"));

    staff("OWNER", get(AdminSiteDesignController.PATH))
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.draft.top.heading").doesNotExist());
    staff("OWNER", put(DRAFT).header(HttpHeaders.IF_MATCH, "\"0\"").content("{}"))
        .andExpect(status().isOk());

    tenant = first;
    staff("OWNER", get(AdminSiteDesignController.PATH))
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.draft.top.heading").value("Fresh momos"));
  }

  private ResultActions visitorsSee() throws Exception {
    return mvc.perform(get(SiteDesignController.PATH).header("X-Tenant", tenant.getSlug()))
        .andExpect(status().isOk());
  }

  private ResultActions preview(Tenant at, String token) throws Exception {
    return mvc.perform(
        get("%s/previews/%s".formatted(SiteDesignController.PATH, token))
            .header("X-Tenant", at.getSlug()));
  }

  /** The first HTML block's id in a design. */
  private String id(ResultActions design) throws Exception {
    return json.readTree(design.andReturn().getResponse().getContentAsString())
        .get("htmlBlocks")
        .get(0)
        .get("id")
        .asString();
  }

  private String token(ResultActions created) throws Exception {
    return json.readTree(
            created
                .andExpect(status().isCreated())
                .andExpect(matchesContract())
                .andReturn()
                .getResponse()
                .getContentAsString())
        .get("token")
        .asString();
  }

  private ResultActions arrange(String version, String order) throws Exception {
    return operator(
        "OPERATOR_ADMIN",
        put(platform("/sections"))
            .header(HttpHeaders.IF_MATCH, "\"%s\"".formatted(version))
            .content(order));
  }

  private String platform(String path) {
    return "/api/v1/platform/tenants/%s/site-design%s".formatted(tenant.getId(), path);
  }

  private ResultActions staff(String role, MockHttpServletRequestBuilder request) throws Exception {
    String token =
        tokens
            .issueForTenant(
                TokenAudience.STAFF, UUID.randomUUID(), tenant.getId(), List.of(role), true)
            .value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private ResultActions operator(String role, MockHttpServletRequestBuilder request)
      throws Exception {
    String token = tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR", role)).value();
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private String lastAuditDetail() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select detail from audit_events where target_type = 'site_design'
            and tenant_id = :tenant order by created_at desc, id desc
            fetch first 1 rows only
            """)
        .param("tenant", tenant.getId())
        .query(String.class)
        .single();
  }

  private List<String> auditActions() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from audit_events where target_type = 'site_design'
            and tenant_id = :tenant order by created_at, id
            """)
        .param("tenant", tenant.getId())
        .query(String.class)
        .list();
  }
}
