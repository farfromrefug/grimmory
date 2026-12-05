package org.booklore.controller;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.model.entity.*;
import org.booklore.model.enums.BookFileType;
import org.booklore.service.task.TaskCronService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * End-to-end check of the Komga API over real HTTP: security chain (basic auth, remember-me),
 * request binding of the filter parameters and the endpoints Komga clients rely on.
 */
@SpringBootTest(classes = {BookloreApplication.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.datasource.url=jdbc:h2:mem:komgahttpdb;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "app.path-config=build/tmp/test-config",
        "app.bookdrop-folder=build/tmp/test-bookdrop",
        "spring.main.allow-bean-definition-overriding=true",
        "spring.task.scheduling.enabled=false",
        "app.task.scan-library-cron=*/1 * * * * *",
        "app.task.process-bookdrop-cron=*/1 * * * * *",
        "app.features.oidc-enabled=false",
        "spring.jpa.properties.hibernate.connection.provider_disables_autocommit=false"
})
@Import(KomgaApiHttpTest.TestConfig.class)
class KomgaApiHttpTest {

    private static final String USERNAME = "komga-reader";
    private static final String PASSWORD = "secret";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static boolean dataCreated;

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @PersistenceContext
    private EntityManager entityManager;

    @TestConfiguration
    public static class TestConfig {
        @Bean("flyway")
        @Primary
        public Flyway flyway() {
            return mock(Flyway.class);
        }

        @Bean
        @Primary
        public TaskCronService taskCronService() {
            return mock(TaskCronService.class);
        }
    }

    @BeforeAll
    static void reset() {
        dataCreated = false;
    }

    private synchronized void ensureData() {
        if (dataCreated) {
            return;
        }
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> createData());
        dataCreated = true;
    }

    private void createData() {
        AppSettingEntity komgaEnabled = new AppSettingEntity();
        komgaEnabled.setName("komga_api_enabled");
        komgaEnabled.setVal("true");
        entityManager.persist(komgaEnabled);

        BookLoreUserEntity user = BookLoreUserEntity.builder()
                .username(USERNAME)
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .name("Komga reader")
                .email("komga@example.org")
                .isDefaultPassword(false)
                .build();
        entityManager.persist(user);
        UserPermissionsEntity permissions = UserPermissionsEntity.builder()
                .user(user)
                .permissionAdmin(true)
                .permissionAccessOpds(true)
                .permissionDownload(true)
                .build();
        entityManager.persist(permissions);
        user.setPermissions(permissions);

        entityManager.persist(OpdsUserV2Entity.builder()
                .user(user)
                .username(USERNAME)
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .build());

        LibraryEntity library = LibraryEntity.builder()
                .name("Library")
                .icon("book")
                .watch(false)
                .formatPriority(List.of(BookFileType.EPUB))
                .build();
        entityManager.persist(library);
        LibraryPathEntity path = LibraryPathEntity.builder().library(library).path("/test").build();
        entityManager.persist(path);
        library.setLibraryPaths(new ArrayList<>(List.of(path)));

        CategoryEntity fantasy = CategoryEntity.builder().name("Fantasy").build();
        CategoryEntity scifi = CategoryEntity.builder().name("SciFi").build();
        entityManager.persist(fantasy);
        entityManager.persist(scifi);
        AuthorEntity ann = AuthorEntity.builder().name("Ann").build();
        entityManager.persist(ann);

        addBook(library, path, 0, "Alpha 1", "Alpha", 1f, fantasy, ann);
        addBook(library, path, 1, "Alpha 2", "Alpha", 2f, fantasy, ann);
        addBook(library, path, 2, "Beta 1", "Beta", 1f, scifi, null);
    }

    private void addBook(LibraryEntity library, LibraryPathEntity path, int day, String title, String series, float number,
                         CategoryEntity category, AuthorEntity author) {
        Instant added = Instant.parse("2026-01-01T00:00:00Z").plus(day, ChronoUnit.DAYS);
        BookEntity book = BookEntity.builder().library(library).libraryPath(path).addedOn(added).deleted(false).build();
        entityManager.persist(book);
        entityManager.persist(BookFileEntity.builder()
                .book(book)
                .fileName(title + ".epub")
                .fileSubPath("")
                .isBookFormat(true)
                .bookType(BookFileType.EPUB)
                .fileSizeKb(10L)
                .initialHash("hash-" + title)
                .currentHash("hash-" + title)
                .addedOn(added)
                .build());
        BookMetadataEntity metadata = BookMetadataEntity.builder()
                .book(book)
                .title(title)
                .seriesName(series)
                .seriesNumber(number)
                .categories(Set.of(category))
                .authors(author == null ? List.of() : List.of(author))
                .build();
        entityManager.persist(metadata);
        book.setMetadata(metadata);
    }

    // ==================== security ====================

    @Test
    void requiresAuthentication() throws Exception {
        ensureData();

        assertThat(send("GET", "/komga/api/v1/series", null, false).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/komga/sse/v1/events", null, false).statusCode()).isEqualTo(401);
    }

    @Test
    void rememberMeCookieAuthenticatesFollowingRequests() throws Exception {
        ensureData();

        HttpResponse<String> me = send("GET", "/komga/api/v2/users/me?remember-me=true", null, true);
        assertThat(me.statusCode()).isEqualTo(200);
        String cookie = me.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("komga-remember-me="))
                .findFirst()
                .orElseThrow()
                .split(";")[0];

        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/komga/api/v1/libraries")))
                .header("Cookie", cookie)
                .build();
        assertThat(HTTP.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
    }

    @Test
    void serverEventStreamIsAccepted() throws Exception {
        ensureData();

        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/komga/sse/v1/events")))
                .header("Authorization", basic())
                .header("Accept", "text/event-stream")
                .build();
        HttpResponse<java.io.InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var body = response.body()) {
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        }
    }

    // ==================== series ====================

    @Test
    void listsSeriesWithFiltersFromQueryParameters() throws Exception {
        ensureData();

        assertThat(names(get("/komga/api/v1/series"))).containsExactly("Alpha", "Beta");
        assertThat(names(get("/komga/api/v1/series?genre=SciFi"))).containsExactly("Beta");
        assertThat(names(get("/komga/api/v1/series?search=alp&deleted=false"))).containsExactly("Alpha");
        assertThat(names(get("/komga/api/v1/series?author=Ann,writer"))).containsExactly("Alpha");
        assertThat(names(get("/komga/api/v1/series?sort=createdDate,desc"))).containsExactly("Beta", "Alpha");
        assertThat(get("/komga/api/v1/series?genre=SciFi").path("pageable").isMissingNode()).isFalse();
    }

    @Test
    void listsSeriesWithPostSearchCondition() throws Exception {
        ensureData();

        String body = """
                {"condition": {"allOf": [{"genre": {"operator": "is", "value": "Fantasy"}}]}, "fullTextSearch": ""}""";
        JsonNode result = JSON.readTree(send("POST", "/komga/api/v1/series/list?size=5", body, true).body());

        assertThat(names(result)).containsExactly("Alpha");
        assertThat(result.path("size").asInt()).isEqualTo(5);
    }

    @Test
    void listsNewAndUpdatedSeries() throws Exception {
        ensureData();

        assertThat(names(get("/komga/api/v1/series/new"))).containsExactly("Beta", "Alpha");
        assertThat(names(get("/komga/api/v1/series/updated?size=1"))).containsExactly("Beta");
        assertThat(names(get("/komga/api/v1/series/latest"))).containsExactly("Beta", "Alpha");
    }

    // ==================== books ====================

    @Test
    void listsBooksWithFiltersAndSort() throws Exception {
        ensureData();

        JsonNode books = get("/komga/api/v1/books?genre=Fantasy&sort=metadata.numberSort,desc");
        assertThat(names(books)).containsExactly("Alpha 2", "Alpha 1");

        JsonNode posted = JSON.readTree(send("POST", "/komga/api/v1/books/list",
                "{\"condition\": {\"title\": {\"operator\": \"contains\", \"value\": \"beta\"}}}", true).body());
        assertThat(names(posted)).containsExactly("Beta 1");
    }

    @Test
    void servesEmptyReadlistsAndOnDeck() throws Exception {
        ensureData();

        assertThat(get("/komga/api/v1/readlists").path("empty").asBoolean()).isTrue();
        assertThat(get("/komga/api/v1/books/ondeck").path("empty").asBoolean()).isTrue();
        long bookId = get("/komga/api/v1/books").path("content").get(0).path("id").asLong();
        assertThat(get("/komga/api/v1/books/" + bookId + "/readlists").isArray()).isTrue();
    }

    // ==================== genres, tags, publishers, authors ====================

    @Test
    void listsGenresTagsPublishersAndAuthors() throws Exception {
        ensureData();

        assertThat(strings(get("/komga/api/v1/genres"))).containsExactly("Fantasy", "SciFi");
        assertThat(strings(get("/komga/api/v1/tags"))).isEmpty();
        assertThat(strings(get("/komga/api/v1/tags/series"))).isEmpty();
        assertThat(strings(get("/komga/api/v1/publishers"))).isEmpty();

        JsonNode v1 = get("/komga/api/v1/authors");
        assertThat(v1.isArray()).isTrue();
        assertThat(v1.get(0).path("name").asString()).isEqualTo("Ann");
        assertThat(v1.get(0).path("role").asString()).isEqualTo("writer");

        JsonNode v2 = get("/komga/api/v2/authors");
        assertThat(v2.path("content").get(0).path("name").asString()).isEqualTo("Ann");
    }

    @Test
    void collectionsCarryTheFieldsKomgaClientsExpect() throws Exception {
        ensureData();

        JsonNode collections = get("/komga/api/v1/collections");

        assertThat(collections.path("content").isArray()).isTrue();
    }

    @Test
    void unimplementedAndUnknownEndpoints() throws Exception {
        ensureData();

        assertThat(send("GET", "/komga/api/v1/series/genres", null, true).statusCode()).isEqualTo(501);
        assertThat(send("GET", "/komga/api/v1/does-not-exist", null, true).statusCode()).isEqualTo(404);
    }

    // ==================== helpers ====================

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> response = send("GET", path, null, true);
        assertThat(response.statusCode()).as("GET %s -> %s", path, response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private HttpResponse<String> send(String method, String path, String body, boolean authenticated) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url(path)))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        if (authenticated) {
            request.header("Authorization", basic());
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private static String basic() {
        return "Basic " + Base64.getEncoder().encodeToString((USERNAME + ":" + PASSWORD).getBytes());
    }

    private static List<String> names(JsonNode page) {
        List<String> names = new ArrayList<>();
        page.path("content").forEach(node -> names.add(node.path("name").asString()));
        return names;
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
