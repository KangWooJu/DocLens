package io.github.kangwooju.doclens.pipeline.pack.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.pipeline.global.store.ObjectStore;
import io.github.kangwooju.doclens.pipeline.pack.BuildFixtures;
import io.github.kangwooju.doclens.pipeline.pack.dto.ArtifactRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildInputConflictException;
import io.github.kangwooju.doclens.pipeline.pack.exception.ProcessingConfigMismatchException;
import io.github.kangwooju.doclens.pipeline.pack.exception.StageNondeterminismException;
import io.github.kangwooju.doclens.pipeline.pack.service.BuildService;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;
import io.github.kangwooju.doclens.pipeline.parse.service.DocumentParseService;
import io.github.kangwooju.doclens.pipeline.parse.type.HoldReason;
import io.github.kangwooju.doclens.testsupport.PostgresTestConfiguration;

@SpringBootTest(properties = "doclens.pipeline.read-concurrency=3")
@Import(PostgresTestConfiguration.class)
@DisplayName("원본에서 봉인까지 ingest")
class IngestTests {

    private static final String BASE_URL = "https://docs.spring.io/spring-boot/4.1.2/reference/features/";

    @TempDir
    static Path objectRoot;

    @Autowired
    private PackBuildFacade facade;

    @Autowired
    private BuildService buildService;

    @Autowired
    private JdbcClient jdbcClient;

    @MockitoSpyBean
    private ObjectStore objectStore;

    @MockitoSpyBean
    private DocumentParseService documentParseService;

    // 시험 object root 지정
    @DynamicPropertySource
    static void objectRoot(DynamicPropertyRegistry registry) {

        registry
                .add(
                        "doclens.pipeline.object-root",
                        () -> objectRoot
                                .toString()
                );
    }

    // 시험마다 pipeline 표와 원본 파일 비우기
    @BeforeEach
    void clean() throws IOException {

        jdbcClient
                .sql("TRUNCATE pipeline.builds CASCADE")
                .update();

        try (Stream<Path> files = Files
                .walk(objectRoot)) {
            for (Path path : files
                    .sorted((left, right) -> right
                            .compareTo(left))
                    .toList()) {
                if (!path
                        .equals(objectRoot)) {
                    Files
                            .delete(path);
                }
            }
        }
    }

    @Test
    @DisplayName("첫 ingest는 문서마다 산출물을 저장하고 봉인, PARSE와 CHUNK 영수증")
    void sealsAfterAllArtifacts() throws IOException {

        BuildResult result = facade
                .ingest(request(List
                        .of(
                                source(
                                        "reference.html",
                                        "reference.html"
                                ),
                                source(
                                        "f16-sections-tabs-table-links.html",
                                        "f16.html"
                                )
                        )));

        assertEquals(
                BuildStatus.SEALED,
                result
                        .status()
        );
        assertEquals(
                2,
                count("SELECT count(*) FROM pipeline.document_artifacts WHERE outcome = 'DONE'")
        );
        assertEquals(
                List
                        .of(
                                "CHUNK",
                                "PARSE"
                        ),
                jdbcClient
                        .sql("SELECT stage FROM pipeline.verified_stage_results ORDER BY stage")
                        .query(String.class)
                        .list()
        );
    }

    @Test
    @DisplayName("같은 요청 재전송은 같은 Build, 행 수 그대로")
    void resendsIdempotently() throws IOException {

        BuildRequest request = request(List
                .of(source(
                        "reference.html",
                        "reference.html"
                )));
        BuildResult first = facade
                .ingest(request);
        BuildResult second = facade
                .ingest(request);

        assertEquals(
                first
                        .buildId(),
                second
                        .buildId()
        );
        assertEquals(
                1,
                count("SELECT count(*) FROM pipeline.builds")
        );
        assertEquals(
                1,
                count("SELECT count(*) FROM pipeline.document_artifacts")
        );
        assertEquals(
                2,
                count("SELECT count(*) FROM pipeline.verified_stage_results")
        );
    }

    @Test
    @DisplayName("같은 작업 키에 다른 원본이면 충돌")
    void rejectsDifferentSourcesForSameJob() throws IOException {

        SourceEntry original = source(
                "reference.html",
                "reference.html"
        );

        facade
                .ingest(request(List
                        .of(original)));

        SourceEntry changed = new SourceEntry(
                original
                        .documentId(),
                original
                        .documentType(),
                original
                        .canonicalUrl(),
                original
                        .originalUrl(),
                original
                        .finalUrl(),
                "snap-other",
                original
                        .rawSha256(),
                original
                        .rawObjectKey()
        );

        assertThrows(
                BuildInputConflictException.class,
                () -> facade
                        .ingest(request(List
                                .of(changed)))
        );
    }

    @Test
    @DisplayName("요청 처리 설정 hash가 다르면 Build 행을 쓰기 전에 거부")
    void rejectsConfigMismatchBeforeWriting() throws IOException {

        BuildRequest valid = request(List
                .of(source(
                        "reference.html",
                        "reference.html"
                )));

        assertThrows(
                ProcessingConfigMismatchException.class,
                () -> facade
                        .ingest(new BuildRequest(
                                valid
                                        .project(),
                                valid
                                        .exactVersion(),
                                valid
                                        .applicability(),
                                valid
                                        .inputScopeKey(),
                                valid
                                        .runInputSnapshotHash(),
                                hash('9'),
                                null,
                                valid
                                        .sources(),
                                valid
                                        .includes()
                        ))
        );
        assertEquals(
                0,
                count("SELECT count(*) FROM pipeline.builds")
        );
    }

    @Test
    @DisplayName("프로필이 맞지 않는 문서는 보류, Build는 NEEDS_REVIEW, 재전송 결과에도 보류 목록")
    void holdsUnmatchedDocument() throws IOException {

        BuildRequest request = request(List
                .of(
                        source(
                                "reference.html",
                                "reference.html"
                        ),
                        sourceAt(
                                "f16-sections-tabs-table-links.html",
                                "https://docs.spring.io/spring-boot/4.1.2/how-to/f16.html"
                        )
                ));
        BuildResult first = facade
                .ingest(request);
        BuildResult resent = facade
                .ingest(request);

        assertEquals(
                BuildStatus.NEEDS_REVIEW,
                first
                        .status()
        );
        assertEquals(
                HoldReason.SELECTOR_UNVERIFIED,
                resent
                        .holds()
                        .getFirst()
                        .reason()
        );
        assertEquals(
                0,
                count("SELECT count(*) FROM pipeline.verified_stage_results")
        );
    }

    @Test
    @DisplayName("원본 파일이 없으면 있는 문서만 저장하고 RUNNING, 파일이 생긴 뒤 재전송하면 봉인")
    void resumesAfterMissingSource() throws IOException {

        SourceEntry present = source(
                "reference.html",
                "reference.html"
        );
        SourceEntry later = source(
                "f16-sections-tabs-table-links.html",
                "f16.html"
        );
        Path laterFile = objectRoot
                .resolve(later
                        .rawObjectKey());
        byte[] laterBytes = Files
                .readAllBytes(laterFile);
        BuildRequest request = request(List
                .of(
                        present,
                        later
                ));

        Files
                .delete(laterFile);

        assertEquals(
                BuildStatus.RUNNING,
                facade
                        .ingest(request)
                        .status()
        );
        assertEquals(
                1,
                count("SELECT count(*) FROM pipeline.document_artifacts")
        );

        Files
                .write(
                        laterFile,
                        laterBytes
                );

        assertEquals(
                BuildStatus.SEALED,
                facade
                        .ingest(request)
                        .status()
        );
    }

    @Test
    @DisplayName("원본 bytes가 rawSha256과 다르면 FAILED, 재전송도 FAILED")
    void failsOnRawHashMismatch() throws IOException {

        SourceEntry source = source(
                "reference.html",
                "reference.html"
        );
        BuildRequest request = request(List
                .of(source));

        Files
                .writeString(
                        objectRoot
                                .resolve(source
                                        .rawObjectKey()),
                        "<html>changed</html>"
                );

        BuildResult failed = facade
                .ingest(request);

        assertEquals(
                BuildStatus.FAILED,
                failed
                        .status()
        );
        assertNotNull(failed
                .failureReason());
        assertEquals(
                BuildStatus.FAILED,
                facade
                        .ingest(request)
                        .status()
        );
    }

    @Test
    @DisplayName("저장한 산출물과 다른 산출물이 오면 비결정성 예외, 처음 행은 그대로")
    void detectsNondeterminism() throws IOException {

        SourceEntry source = source(
                "reference.html",
                "reference.html"
        );
        UUID buildId = facade
                .ingest(request(List
                        .of(source)))
                .buildId();
        String stored = storedPackSha(
                buildId,
                source
                        .documentId()
        );
        ArtifactRow different = buildService
                .prepareArtifact(
                        ParseFixtures
                                .source(ParseFixtures
                                        .html("f16-sections-tabs-table-links.html")),
                        BuildFixtures
                                .structured("f16-sections-tabs-table-links.html"),
                        BuildFixtures
                                .packDocument("f16-sections-tabs-table-links.html"),
                        Map
                                .of()
                );

        assertThrows(
                StageNondeterminismException.class,
                () -> buildService
                        .saveArtifact(
                                buildId,
                                source
                                        .documentId(),
                                different
                        )
        );
        assertEquals(
                stored,
                storedPackSha(
                        buildId,
                        source
                                .documentId()
                )
        );
    }

    @Test
    @DisplayName("문서 100,001개 요청은 입력 오류, Build 행 없음")
    void rejectsTooManyDocuments() {

        List<SourceEntry> sources = new ArrayList<>();

        for (int index = 0; index <= 100_000; index++) {
            sources
                    .add(new SourceEntry(
                            CanonicalJson
                                    .sha256(Integer
                                            .toString(index)),
                            DocumentType.REFERENCE,
                            BASE_URL + index + ".html",
                            BASE_URL + index + ".html",
                            BASE_URL + index + ".html",
                            "snap-1",
                            hash('a'),
                            "raw/spring-boot/4.1.2/" + index + ".html"
                    ));
        }

        assertThrows(
                IllegalArgumentException.class,
                () -> facade
                        .ingest(request(sources))
        );
        assertEquals(
                0,
                count("SELECT count(*) FROM pipeline.builds")
        );
    }

    @Test
    @DisplayName("원본 1,000개는 한 문장으로 저장, 파일이 없으면 RUNNING")
    void insertsManySourcesAtOnce() {

        List<SourceEntry> sources = new ArrayList<>();

        for (int index = 0; index < 1_000; index++) {
            sources
                    .add(new SourceEntry(
                            CanonicalJson
                                    .sha256(Integer
                                            .toString(index)),
                            DocumentType.REFERENCE,
                            BASE_URL + index + ".html",
                            BASE_URL + index + ".html",
                            BASE_URL + index + ".html",
                            "snap-1",
                            hash('a'),
                            "raw/spring-boot/4.1.2/" + index + ".html"
                    ));
        }

        assertEquals(
                BuildStatus.RUNNING,
                facade
                        .ingest(request(sources))
                        .status()
        );
        assertEquals(
                1_000,
                count("SELECT count(*) FROM pipeline.build_sources")
        );
    }

    @Test
    @DisplayName("include가 없는 요청의 원본 digest는 include 도입 전 값과 같음")
    void keepsSourceDigestWithoutIncludes() throws IOException {

        UUID buildId = facade
                .ingest(request(List
                        .of(source(
                                "reference.html",
                                "reference.html"
                        ))))
                .buildId();

        assertEquals(
                "sha256:8b07b8dd1ba12cddfd2774bf8c2531d1de19d45ffeaebd033efea69b92a8ca0d",
                jdbcClient
                        .sql("SELECT source_digest FROM pipeline.builds WHERE build_id = ?")
                        .param(buildId)
                        .query(String.class)
                        .single()
        );
    }

    @Test
    @DisplayName("같은 작업 키에 include가 다르면 충돌")
    void rejectsDifferentIncludesForSameJob() throws IOException {

        List<SourceEntry> sources = List
                .of(source(
                        "reference.html",
                        "reference.html"
                ));

        facade
                .ingest(request(
                        sources,
                        List
                                .of(include(
                                        "gradle.properties",
                                        "version=4.1.2\n"
                                ))
                ));

        assertThrows(
                BuildInputConflictException.class,
                () -> facade
                        .ingest(request(
                                sources,
                                List
                                        .of(include(
                                                "gradle.properties",
                                                "version=4.1.3\n"
                                        ))
                        ))
        );
    }

    @Test
    @DisplayName("include bytes가 rawSha256과 다르면 문서를 파싱하지 않고 FAILED")
    void failsOnIncludeHashMismatch() throws IOException {

        SourceEntry include = include(
                "gradle.properties",
                "version=4.1.2\n"
        );

        Files
                .writeString(
                        objectRoot
                                .resolve(include
                                        .rawObjectKey()),
                        "version=changed\n"
                );

        BuildResult failed = facade
                .ingest(request(
                        List
                                .of(source(
                                        "reference.html",
                                        "reference.html"
                                )),
                        List
                                .of(include)
                ));

        assertEquals(
                BuildStatus.FAILED,
                failed
                        .status()
        );
        assertEquals(
                0,
                count("SELECT count(*) FROM pipeline.document_artifacts")
        );
    }

    @Test
    @DisplayName("include 객체가 없으면 보류와 산출물 없이 RUNNING, 객체가 생긴 뒤 재전송하면 봉인")
    void resumesAfterMissingInclude() throws IOException {

        SourceEntry include = include(
                "gradle.properties",
                "version=4.1.2\n"
        );
        Path includeFile = objectRoot
                .resolve(include
                        .rawObjectKey());
        byte[] includeBytes = Files
                .readAllBytes(includeFile);
        BuildRequest request = request(
                List
                        .of(
                                source(
                                        "reference.html",
                                        "reference.html"
                                ),
                                source(
                                        "f16-sections-tabs-table-links.html",
                                        "f16.html"
                                )
                        ),
                List
                        .of(include)
        );

        Files
                .delete(includeFile);

        BuildResult waiting = facade
                .ingest(request);

        assertEquals(
                BuildStatus.RUNNING,
                waiting
                        .status()
        );
        assertEquals(
                List
                        .of(),
                waiting
                        .holds()
        );
        assertEquals(
                0,
                count("SELECT count(*) FROM pipeline.document_artifacts")
        );

        Files
                .write(
                        includeFile,
                        includeBytes
                );

        assertEquals(
                BuildStatus.SEALED,
                facade
                        .ingest(request)
                        .status()
        );
        assertEquals(
                2,
                count("SELECT count(*) FROM pipeline.document_artifacts WHERE outcome = 'DONE'")
        );
    }

    @Test
    @DisplayName("파싱 전 입력은 read-concurrency개까지 동시에 읽음")
    void readsInputsConcurrently() throws IOException {

        List<SourceEntry> includes = new ArrayList<>();

        for (int index = 0; index < 8; index++) {
            includes
                    .add(include(
                            "include-" + index + ".properties",
                            "value=" + index + "\n"
                    ));
        }

        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();

        doAnswer(invocation -> {
            peak
                    .accumulateAndGet(
                            running
                                    .incrementAndGet(),
                            Math::max
                    );

            try {
                Thread
                        .sleep(100);

                return invocation
                        .callRealMethod();
            } finally {
                running
                        .decrementAndGet();
            }
        })
                .when(objectStore)
                .read(anyString());

        assertEquals(
                BuildStatus.SEALED,
                facade
                        .ingest(request(
                                List
                                        .of(source(
                                                "reference.html",
                                                "reference.html"
                                        )),
                                includes
                        ))
                        .status()
        );
        assertTrue(
                peak
                        .get() > 1,
                "peak " + peak
                        .get()
        );
        assertTrue(
                peak
                        .get() <= 3,
                "peak " + peak
                        .get()
        );
    }

    @Test
    @DisplayName("ingest 한 번에 원본과 include 객체를 하나씩 한 번만 읽음, AsciiDoc 원본 포함")
    void readsEachObjectOnce() throws IOException {

        List<SourceEntry> includes = new ArrayList<>();

        for (String url : ParseFixtures
                .asciidocIncludes()
                .keySet()) {
            includes
                    .add(asciidoc(
                            url
                                    .substring(ParseFixtures.RAW_ROOT
                                            .length()),
                            DocumentType.EXAMPLE
                    ));
        }

        includes
                .add(asciidoc(
                        "gradle.properties",
                        DocumentType.EXAMPLE
                ));

        List<SourceEntry> sources = List
                .of(
                        asciidoc(
                                ParseFixtures.PAGES + "sample.adoc",
                                DocumentType.REFERENCE
                        ),
                        asciidoc(
                                ParseFixtures.PAGES + "nested/deep.adoc",
                                DocumentType.REFERENCE
                        ),
                        source(
                                "reference.html",
                                "reference.html"
                        )
                );

        assertEquals(
                BuildStatus.SEALED,
                facade
                        .ingest(request(
                                sources,
                                includes
                        ))
                        .status()
        );

        for (SourceEntry entry : Stream
                .concat(
                        sources
                                .stream(),
                        includes
                                .stream()
                )
                .toList()) {
            verify(
                    objectStore,
                    times(1)
            )
                    .read(entry
                            .rawObjectKey());
        }
    }

    @Test
    @DisplayName("앞 include bytes가 다르고 뒤 include 객체가 없으면 순서상 먼저인 불일치로 FAILED")
    void failsOnEarlierMismatchBeforeLaterMissing() throws IOException {

        SourceEntry changed = include(
                "gradle.properties",
                "version=4.1.2\n"
        );
        SourceEntry missing = include(
                "settings.gradle",
                "rootProject.name = 'spring-boot'\n"
        );

        Files
                .writeString(
                        objectRoot
                                .resolve(changed
                                        .rawObjectKey()),
                        "version=changed\n"
                );
        Files
                .delete(objectRoot
                        .resolve(missing
                                .rawObjectKey()));

        assertEquals(
                BuildStatus.FAILED,
                facade
                        .ingest(request(
                                List
                                        .of(source(
                                                "reference.html",
                                                "reference.html"
                                        )),
                                List
                                        .of(
                                                changed,
                                                missing
                                        )
                        ))
                        .status()
        );
    }

    @Test
    @DisplayName("앞 include 객체가 없고 뒤 include bytes가 다르면 순서상 먼저인 없음으로 RUNNING")
    void waitsOnEarlierMissingBeforeLaterMismatch() throws IOException {

        SourceEntry missing = include(
                "settings.gradle",
                "rootProject.name = 'spring-boot'\n"
        );
        SourceEntry changed = include(
                "gradle.properties",
                "version=4.1.2\n"
        );

        Files
                .delete(objectRoot
                        .resolve(missing
                                .rawObjectKey()));
        Files
                .writeString(
                        objectRoot
                                .resolve(changed
                                        .rawObjectKey()),
                        "version=changed\n"
                );

        assertEquals(
                BuildStatus.RUNNING,
                facade
                        .ingest(request(
                                List
                                        .of(source(
                                                "reference.html",
                                                "reference.html"
                                        )),
                                List
                                        .of(
                                                missing,
                                                changed
                                        )
                        ))
                        .status()
        );
        assertEquals(
                0,
                count("SELECT count(*) FROM pipeline.document_artifacts")
        );
    }

    @Test
    @DisplayName("파싱 중 멈춘 Build를 재개하면 남은 문서와 그 문서가 찾는 입력만 읽고 처음부터 만든 Build와 같은 산출물")
    void resumeReadsOnlyWhatPendingDocumentsUse() throws IOException {

        SourceEntry unused = include(
                "unused.properties",
                "unused=true\n"
        );
        BuildRequest request = asciidocPages(unused);

        killSecondParse();

        assertThrows(
                IllegalStateException.class,
                () -> facade
                        .ingest(request)
        );
        assertEquals(
                1,
                count("SELECT count(*) FROM pipeline.document_artifacts")
        );

        clearInvocations(objectStore);

        assertEquals(
                BuildStatus.SEALED,
                facade
                        .ingest(request)
                        .status()
        );
        verify(
                objectStore,
                never()
        )
                .read(unused
                        .rawObjectKey());

        for (SourceEntry entry : Stream
                .concat(
                        request
                                .sources()
                                .stream(),
                        request
                                .includes()
                                .stream()
                )
                .toList()) {
            verify(
                    objectStore,
                    atMost(1)
            )
                    .read(entry
                            .rawObjectKey());
        }

        List<Map<String, Object>> resumed = artifacts();

        jdbcClient
                .sql("TRUNCATE pipeline.builds CASCADE")
                .update();

        assertEquals(
                BuildStatus.SEALED,
                facade
                        .ingest(request)
                        .status()
        );
        assertEquals(
                artifacts(),
                resumed
        );
    }

    @Test
    @DisplayName("재개 중 남은 문서가 찾는 입력 객체가 없으면 그 문서 산출물과 보류 없이 RUNNING, 객체가 생긴 뒤 재전송하면 봉인")
    void resumeWaitsWhenPendingInputIsMissing() throws IOException {

        BuildRequest request = asciidocPages(include(
                "unused.properties",
                "unused=true\n"
        ));

        killSecondParse();

        assertThrows(
                IllegalStateException.class,
                () -> facade
                        .ingest(request)
        );

        // 남은 문서 원본만 두고 그 문서가 찾을 수 있는 입력 전부를 지움
        String saved = jdbcClient
                .sql("SELECT document_id FROM pipeline.document_artifacts")
                .query(String.class)
                .single();
        Map<Path, byte[]> removed = new HashMap<>();

        for (SourceEntry entry : Stream
                .concat(
                        request
                                .sources()
                                .stream()
                                .filter(source -> source
                                        .documentId()
                                        .equals(saved)),
                        request
                                .includes()
                                .stream()
                )
                .toList()) {
            Path file = objectRoot
                    .resolve(entry
                            .rawObjectKey());

            if (!removed
                    .containsKey(file)) {
                removed
                        .put(
                                file,
                                Files
                                        .readAllBytes(file)
                        );
                Files
                        .delete(file);
            }
        }

        BuildResult waiting = facade
                .ingest(request);

        assertEquals(
                BuildStatus.RUNNING,
                waiting
                        .status()
        );
        assertEquals(
                List
                        .of(),
                waiting
                        .holds()
        );
        assertEquals(
                1,
                count("SELECT count(*) FROM pipeline.document_artifacts")
        );

        for (Map.Entry<Path, byte[]> file : removed
                .entrySet()) {
            Files
                    .write(
                            file
                                    .getKey(),
                            file
                                    .getValue()
                    );
        }

        assertEquals(
                BuildStatus.SEALED,
                facade
                        .ingest(request)
                        .status()
        );
        assertEquals(
                2,
                count("SELECT count(*) FROM pipeline.document_artifacts WHERE outcome = 'DONE'")
        );
    }

    // 서로 xref로 가리키는 AsciiDoc 쪽 둘과 fixture include 전부, 덧붙일 include 하나
    private static BuildRequest asciidocPages(SourceEntry extra) throws IOException {

        List<SourceEntry> includes = new ArrayList<>();

        for (String url : ParseFixtures
                .asciidocIncludes()
                .keySet()) {
            includes
                    .add(asciidoc(
                            url
                                    .substring(ParseFixtures.RAW_ROOT
                                            .length()),
                            DocumentType.EXAMPLE
                    ));
        }

        includes
                .add(asciidoc(
                        "gradle.properties",
                        DocumentType.EXAMPLE
                ));
        includes
                .add(extra);

        return request(
                List
                        .of(
                                asciidoc(
                                        ParseFixtures.PAGES + "sample.adoc",
                                        DocumentType.REFERENCE
                                ),
                                asciidoc(
                                        ParseFixtures.PAGES + "nested/deep.adoc",
                                        DocumentType.REFERENCE
                                )
                        ),
                includes
        );
    }

    // 두 번째 파싱 한 번만 실패시키는 강제 종료 흉내
    private void killSecondParse() {

        AtomicInteger calls = new AtomicInteger();

        doAnswer(invocation -> {
            if (calls
                    .incrementAndGet() == 2) {
                throw new IllegalStateException("killed during parse");
            }

            return invocation
                    .callRealMethod();
        })
                .when(documentParseService)
                .parse(
                        any(SourceDocument.class),
                        anyMap()
                );
    }

    // documentId 순서의 산출물 결과와 hash
    private List<Map<String, Object>> artifacts() {

        return jdbcClient
                .sql("SELECT document_id, outcome, structured_sha256, pack_document_sha256 FROM pipeline.document_artifacts ORDER BY document_id")
                .query()
                .listOfRows();
    }

    // 고정 범위 값과 현재 처리 설정 hash의 include 없는 요청
    private static BuildRequest request(List<SourceEntry> sources) {

        return request(
                sources,
                List
                        .of()
        );
    }

    // 고정 범위 값과 현재 처리 설정 hash의 요청
    private static BuildRequest request(
            List<SourceEntry> sources,
            List<SourceEntry> includes
    ) {

        return new BuildRequest(
                "spring-boot",
                "4.1.2",
                "EXACT_RELEASE",
                hash('1'),
                hash('2'),
                BuildFixtures
                        .currentHash(),
                null,
                sources,
                includes
        );
    }

    // 내용을 raw 경로에 쓰고 commit 고정 원본 URL로 만든 예시 include
    private static SourceEntry include(
            String path,
            String content
    ) throws IOException {

        return raw(
                ParseFixtures.RAW_ROOT + path,
                DocumentType.EXAMPLE,
                content
                        .getBytes(StandardCharsets.UTF_8)
        );
    }

    // AsciiDoc fixture 파일을 raw 경로에 쓰고 commit 고정 원본 URL로 만든 원본, 경로는 fixture 뿌리 기준 저장소 경로
    private static SourceEntry asciidoc(
            String repositoryPath,
            DocumentType documentType
    ) throws IOException {

        return raw(
                ParseFixtures.RAW_ROOT + repositoryPath,
                documentType,
                ParseFixtures
                        .asciidocBytes(repositoryPath)
        );
    }

    // bytes를 hash 이름의 raw 경로에 쓰고 지정 URL과 종류로 만든 원본
    private static SourceEntry raw(
            String url,
            DocumentType documentType,
            byte[] bytes
    ) throws IOException {

        String key = "raw/spring-boot/4.1.2/" + sha256(bytes)
                .substring(7) + ".txt";
        Path file = objectRoot
                .resolve(key);

        Files
                .createDirectories(file
                        .getParent());
        Files
                .write(
                        file,
                        bytes
                );

        return new SourceEntry(
                CanonicalJson
                        .sha256(url),
                documentType,
                url,
                url,
                url,
                "snap-1",
                sha256(bytes),
                key
        );
    }

    // fixture를 raw 경로에 쓰고 Reference URL로 만든 원본
    private static SourceEntry source(
            String fixture,
            String page
    ) throws IOException {

        return sourceAt(
                fixture,
                BASE_URL + page
        );
    }

    // fixture를 raw 경로에 쓰고 지정 URL로 만든 원본
    private static SourceEntry sourceAt(
            String fixture,
            String url
    ) throws IOException {

        byte[] bytes = ParseFixtures
                .html(fixture)
                .getBytes(StandardCharsets.UTF_8);
        String key = "raw/spring-boot/4.1.2/" + fixture;
        Path file = objectRoot
                .resolve(key);

        Files
                .createDirectories(file
                        .getParent());
        Files
                .write(
                        file,
                        bytes
                );

        return new SourceEntry(
                CanonicalJson
                        .sha256(url),
                DocumentType.REFERENCE,
                url,
                url,
                url,
                "snap-1",
                sha256(bytes),
                key
        );
    }

    // 저장한 CHUNK 산출물 hash
    private String storedPackSha(
            UUID buildId,
            String documentId
    ) {

        return jdbcClient
                .sql("SELECT pack_document_sha256 FROM pipeline.document_artifacts WHERE build_id = ? AND document_id = ?")
                .params(
                        buildId,
                        documentId
                )
                .query(String.class)
                .single();
    }

    // bytes의 sha256: 접두 hex
    private static String sha256(byte[] bytes) {

        try {
            return "sha256:" + HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // sha256: 접두와 같은 문자 64개
    private static String hash(char value) {

        return "sha256:" + String
                .valueOf(value)
                .repeat(64);
    }

    // 정수 하나를 돌려주는 SQL 결과
    private int count(String sql) {

        return jdbcClient
                .sql(sql)
                .query(Integer.class)
                .single();
    }
}
