package io.github.kangwooju.doclens.pipeline.pack.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.pipeline.collected.exception.CollectedRunIncompleteException;
import io.github.kangwooju.doclens.pipeline.pack.BuildFixtures;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalReport;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildFailedException;
import io.github.kangwooju.doclens.pipeline.pack.policy.LegalGatePolicy;
import io.github.kangwooju.doclens.pipeline.pack.policy.ProcessingConfigPolicy;
import io.github.kangwooju.doclens.pipeline.pack.service.LegalGateService;
import io.github.kangwooju.doclens.pipeline.pack.store.LegalCopyStore;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.testsupport.CollectedRunFixtures;
import io.github.kangwooju.doclens.testsupport.CollectedRunFixtures.Bundle;
import io.github.kangwooju.doclens.testsupport.CollectedRunFixtures.Document;
import io.github.kangwooju.doclens.testsupport.PackRequestFixtures;
import io.github.kangwooju.doclens.testsupport.PostgresTestConfiguration;
import io.github.kangwooju.doclens.testsupport.S3MockTestConfiguration;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "doclens.pipeline.object-store=s3")
@Import({
        PostgresTestConfiguration.class,
        S3MockTestConfiguration.class
})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("S3에 올린 collector readyRun 묶음의 processRequest로 Build와 Pack 업로드")
class CollectedBuildTests {

    @TempDir
    static Path objectRoot;

    @Autowired
    private PackBuildFacade facade;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private S3Client s3Client;

    @MockitoSpyBean
    private LegalGateService legalGateService;

    @MockitoSpyBean
    private LegalCopyStore legalCopyStore;

    // 시험 Pack 작업 디렉터리 지정
    @DynamicPropertySource
    static void objectRoot(DynamicPropertyRegistry registry) {

        registry
                .add(
                        "doclens.pipeline.object-root",
                        () -> objectRoot
                                .toString()
                );
    }

    // 시험마다 Build 표와 이전 시험의 발행 manifest 비움, 발행 번호가 다시 1부터라서
    @BeforeEach
    void truncate() {

        jdbcClient
                .sql("TRUNCATE pipeline.builds CASCADE")
                .update();

        for (S3Object object : s3Client
                .listObjectsV2(ListObjectsV2Request
                        .builder()
                        .bucket(S3MockTestConfiguration.BUCKET)
                        .prefix("packs/spring-boot-4.1.2/publications/")
                        .build())
                .contents()) {
            s3Client
                    .deleteObject(DeleteObjectRequest
                            .builder()
                            .bucket(S3MockTestConfiguration.BUCKET)
                            .key(object
                                    .key())
                            .build());
        }
    }

    @Test
    @DisplayName("발행 관문 C1 위반 0인 git fixture readyRun은 SUCCEEDED와 발행 번호 1, Pack이 S3 packs 경로에 같은 checksum, 보고 JSON은 mode block과 빈 위반, include 목록")
    void buildsCollectedRunWithoutLegalViolations() {

        BuildResult result = process(CollectedRunFixtures
                .gitBundle());

        assertEquals(
                BuildStatus.SUCCEEDED,
                result
                        .status()
        );
        assertEquals(
                1L,
                jdbcClient
                        .sql("SELECT publication_sequence FROM pipeline.builds WHERE build_id = ?")
                        .param(result
                                .buildId())
                        .query(Long.class)
                        .single()
        );
        assertTrue(result
                .pack()
                .objectKey()
                .matches("packs/spring-boot-4\\.1\\.2/" + result
                        .buildId() + "/[0-9a-f]{64}\\.pack"));
        assertEquals(
                result
                        .pack()
                        .checksum(),
                CollectedRunFixtures
                        .sha256(s3Client
                                .getObjectAsBytes(GetObjectRequest
                                        .builder()
                                        .bucket(S3MockTestConfiguration.BUCKET)
                                        .key(result
                                                .pack()
                                                .objectKey())
                                        .build())
                                .asByteArray())
        );

        JsonNode report = report(result
                .pack()
                .objectKey());

        assertEquals(
                LegalGatePolicy.MODE,
                report
                        .path("mode")
                        .asString()
        );
        assertEquals(
                0,
                report
                        .path("violations")
                        .size()
        );
        assertTrue(report
                .path("includes")
                .size() > 0);

        for (JsonNode include : report
                .path("includes")) {
            assertTrue(include
                    .path("url")
                    .asString()
                    .startsWith(CollectedRunFixtures.LEGAL_RAW_ROOT));
            assertTrue(include
                    .path("rawObjectKey")
                    .asString()
                    .startsWith("raw/spring-boot/4.1.2/"));
        }
    }

    @Test
    @DisplayName("합성 git blob readyRun은 예시를 include로 읽어 AsciiDoc 두 쪽 Build SUCCEEDED, Pack에 인용과 include, xref 제목 준 쪽 기록")
    void buildsCollectedGitRun() throws Exception {

        BuildResult result = process(CollectedRunFixtures
                .gitBundle());

        assertEquals(
                BuildStatus.SUCCEEDED,
                result
                        .status()
        );
        assertEquals(
                2,
                jdbcClient
                        .sql("SELECT count(*) FROM pipeline.build_sources WHERE build_id = ?")
                        .param(result
                                .buildId())
                        .query(Integer.class)
                        .single()
        );

        Path pack = objectRoot
                .resolve("git.pack");
        Files
                .write(
                        pack,
                        s3Client
                                .getObjectAsBytes(GetObjectRequest
                                        .builder()
                                        .bucket(S3MockTestConfiguration.BUCKET)
                                        .key(result
                                                .pack()
                                                .objectKey())
                                        .build())
                                .asByteArray()
                );

        try (PackReader reader = PackReader
                .open(pack)) {
            assertEquals(
                    List
                            .of(
                                    CollectedRunFixtures.LEGAL_RAW_ROOT + ParseFixtures.PAGES + "nested/deep.adoc 0",
                                    CollectedRunFixtures.LEGAL_RAW_ROOT + ParseFixtures.PAGES + "sample.adoc 5"
                            ),
                    reader
                            .query(connection -> texts(
                                    connection,
                                    "SELECT url || ' ' || coalesce(json_array_length(source_map_json, '$.includes'), 0) FROM documents ORDER BY url"
                            ))
            );
            assertEquals(
                    List
                            .of(
                                    CollectedRunFixtures.LEGAL_RAW_ROOT + ParseFixtures.PAGES + "nested/deep.adoc " + CollectedRunFixtures.LEGAL_RAW_ROOT + ParseFixtures.PAGES + "sample.adoc",
                                    CollectedRunFixtures.LEGAL_RAW_ROOT + ParseFixtures.PAGES + "sample.adoc -"
                            ),
                    reader
                            .query(connection -> texts(
                                    connection,
                                    "SELECT url || ' ' || coalesce(json_extract(source_map_json, '$.titleSources[0].url'), '-') FROM documents ORDER BY url"
                            ))
            );
            assertEquals(
                    List
                            .of("https://docs.spring.io/spring-boot/4.1/reference/nested/deep.html#deep.intro"),
                    reader
                            .query(connection -> texts(
                                    connection,
                                    "SELECT DISTINCT json_extract(m.value, '$.citation.readerUrl') FROM chunks c"
                                            + " JOIN sections s ON s.section_id = c.section_id, json_each(c.source_map_json) m"
                                            + " WHERE s.anchor = 'deep.intro'"
                            ))
            );
            assertEquals(
                    List
                            .of(ProcessingConfigPolicy.SOURCE_ATTRIBUTION),
                    reader
                            .query(connection -> texts(
                                    connection,
                                    "SELECT json_extract(value, '$') FROM pack_meta WHERE key = 'sourceAttribution'"
                            ))
            );
        }
    }

    @Test
    @DisplayName("발행 관문 C1 위반이 있으면 UPLOAD 전에 Build FAILED와 실패 이유, S3에 Pack과 manifest 없고 발행 번호 없음, 위반은 mode block 보고 JSON에 남김")
    void blocksLegalGateViolations() {

        // HTML 원본 URL은 commit을 고정하지 않아 문서마다 위반
        Bundle bundle = upload(CollectedRunFixtures
                .bundle());

        assertThrows(
                BuildFailedException.class,
                () -> facade
                        .process(processRequest(bundle))
        );

        Map<String, Object> build = buildRow();
        String violation = "source url does not pin commit " + CollectedRunFixtures.LEGAL_COMMIT + ": " + PackRequestFixtures.BASE_URL;
        String reason = (String) build
                .get("failure_reason");

        assertEquals(
                "FAILED",
                build
                        .get("status")
        );
        assertTrue(reason
                .startsWith("legal gate C1 found 2 violations, first: " + violation));
        assertTrue(reason
                .endsWith(LegalGateService.REPORT_SUFFIX));
        assertNull(build
                .get("publication_sequence"));
        assertNull(build
                .get("pack_object_key"));

        List<String> keys = keys("packs/spring-boot-4.1.2/" + build
                .get("build_id") + "/");

        assertEquals(
                1,
                keys
                        .size()
        );
        assertTrue(keys
                .getFirst()
                .endsWith(".pack" + LegalGateService.REPORT_SUFFIX));
        assertEquals(
                List
                        .of(),
                keys("packs/spring-boot-4.1.2/publications/")
        );

        JsonNode report = JsonMapper
                .builder()
                .build()
                .readTree(object(keys
                        .getFirst()));

        assertEquals(
                LegalGatePolicy.MODE,
                report
                        .path("mode")
                        .asString()
        );
        assertEquals(
                2,
                report
                        .path("violations")
                        .size()
        );

        for (JsonNode stored : report
                .path("violations")) {
            assertTrue(stored
                    .asString()
                    .startsWith(violation));
        }
    }

    @Test
    @DisplayName("발행 관문 C1 검사가 예외로 끝나면 실패 닫힘, Build FAILED와 실패 이유, S3에 Pack과 보고 JSON, manifest 없고 발행 번호 없음")
    void blocksWhenLegalGateCheckFails() {

        doThrow(new IllegalStateException("legal copy unreadable"))
                .when(legalGateService)
                .check(
                        any(),
                        any(),
                        any(),
                        any()
                );
        Bundle bundle = upload(CollectedRunFixtures
                .gitBundle());

        assertThrows(
                BuildFailedException.class,
                () -> facade
                        .process(processRequest(bundle))
        );

        Map<String, Object> build = buildRow();

        assertEquals(
                "FAILED",
                build
                        .get("status")
        );
        assertEquals(
                "legal gate C1 check failed: java.lang.IllegalStateException: legal copy unreadable",
                build
                        .get("failure_reason")
        );
        assertNull(build
                .get("publication_sequence"));
        assertEquals(
                List
                        .of(),
                keys("packs/spring-boot-4.1.2/" + build
                        .get("build_id") + "/")
        );
        assertEquals(
                List
                        .of(),
                keys("packs/spring-boot-4.1.2/publications/")
        );
    }

    @Test
    @DisplayName("고정본이 없어 FAILED인 Build는 고정본을 더하면 같은 요청이 새 Build로 SUCCEEDED, 처리 설정 hash는 같음")
    void retriesAsNewBuildWhenPinnedCopyIsAdded() {

        LegalCopyStore empty = new LegalCopyStore(Map
                .of());
        doReturn(empty
                .copy(
                        "spring-boot",
                        "4.1.2"
                ))
                .when(legalCopyStore)
                .copy(
                        "spring-boot",
                        "4.1.2"
                );
        doReturn(empty
                .digest(
                        "spring-boot",
                        "4.1.2"
                ))
                .when(legalCopyStore)
                .digest(
                        "spring-boot",
                        "4.1.2"
                );
        Bundle bundle = upload(CollectedRunFixtures
                .gitBundle());

        assertThrows(
                BuildFailedException.class,
                () -> facade
                        .process(processRequest(bundle))
        );

        Map<String, Object> failed = buildRow();

        assertTrue(((String) failed
                .get("failure_reason"))
                .contains("no pinned legal copy for spring-boot-4.1.2"));

        // 고정본이 있는 원래 저장소
        reset(legalCopyStore);

        facade
                .process(processRequest(bundle));

        assertEquals(
                List
                        .of(
                                "FAILED",
                                "SUCCEEDED"
                        ),
                jdbcClient
                        .sql("SELECT status FROM pipeline.builds ORDER BY status")
                        .query(String.class)
                        .list()
        );
        assertEquals(
                1,
                jdbcClient
                        .sql("SELECT count(DISTINCT processing_config_hash) FROM pipeline.builds")
                        .query(Integer.class)
                        .single()
        );
    }

    @Test
    @DisplayName("발행 스크립트의 C1 읽기 전용 재검사는 Build 시점 보고와 위반(0건), retainedNotices가 같고 원본 하나가 빠지면 읽지 못한 원본 위반 추가")
    void rechecksLegalGateReadOnly(@TempDir Path work) throws IOException {

        Bundle bundle = CollectedRunFixtures
                .gitBundle();
        BuildResult result = process(bundle);
        String objectKey = result
                .pack()
                .objectKey();
        Path pack = Files
                .write(
                        work
                                .resolve("build.pack"),
                        object(objectKey)
                );
        Path report = Files
                .write(
                        work
                                .resolve("legal-report.json"),
                        object(objectKey + LegalGateService.REPORT_SUFFIX)
                );
        Path raw = Files
                .createDirectories(work
                        .resolve("raw"));

        for (Map.Entry<String, byte[]> entry : bundle
                .objects()
                .entrySet()) {
            String key = entry
                    .getKey();

            if (key
                    .startsWith("raw/")) {
                Files
                        .write(
                                raw
                                        .resolve(key
                                                .substring(
                                                        key
                                                                .lastIndexOf('/') + 1,
                                                        key
                                                                .lastIndexOf('.')
                                                )),
                                entry
                                        .getValue()
                        );
            }
        }

        JsonNode stored = JsonMapper
                .builder()
                .build()
                .readTree(Files
                        .readString(report));
        List<String> storedViolations = new ArrayList<>();

        for (JsonNode violation : stored
                .path("violations")) {
            storedViolations
                    .add(violation
                            .asString());
        }

        LegalReport rechecked = new LegalRecheckFacade()
                .recheck(
                        pack,
                        report,
                        raw,
                        work
                                .resolve("recheck.json")
                );

        assertTrue(storedViolations
                .isEmpty());
        assertEquals(
                storedViolations,
                rechecked
                        .violations()
        );
        assertEquals(
                stored
                        .path("retainedNotices")
                        .path("groups")
                        .asInt(),
                rechecked
                        .retainedNoticeGroups()
        );
        assertEquals(
                stored
                        .path("retainedNotices")
                        .path("paths")
                        .asInt(),
                rechecked
                        .retainedNoticePaths()
        );
        assertEquals(
                stored
                        .path("retainedNotices")
                        .path("bytes")
                        .asInt(),
                rechecked
                        .retainedNoticesBytes()
        );

        try (Stream<Path> files = Files
                .list(raw)) {
            Files
                    .delete(files
                            .sorted()
                            .findFirst()
                            .orElseThrow());
        }

        LegalReport missing = new LegalRecheckFacade()
                .recheck(
                        pack,
                        report,
                        raw,
                        work
                                .resolve("recheck-missing.json")
                );

        assertTrue(missing
                .violations()
                .stream()
                .anyMatch(violation -> violation
                        .startsWith("source not readable: ")));
    }

    @Test
    @DisplayName("processRequest Build는 단계 끝 로그를 요청 검증부터 manifest 게시까지 순서대로 남기고 발행 관문은 Pack 작성과 업로드 사이, 새 Pack은 adopted=false")
    void logsStageTimings(CapturedOutput output) {

        process(CollectedRunFixtures
                .gitBundle());

        List<String> stages = new ArrayList<>();
        Matcher ends = Pattern
                .compile("stage=(\\w+) buildId=\\S+ end ms=\\d+")
                .matcher(output
                        .getOut());

        while (ends
                .find()) {
            if (!ends
                    .group(1)
                    .equals("ENGINE_INIT")) {
                stages
                        .add(ends
                                .group(1));
            }
        }

        assertEquals(
                List
                        .of(
                                "VALIDATE_REQUEST",
                                "START",
                                "READ_SOURCES",
                                "PARSE_CHUNK",
                                "SEAL",
                                "PACK_WRITE",
                                "LEGAL_GATE",
                                "UPLOAD",
                                "MARK_SUCCEEDED",
                                "PRUNE",
                                "MANIFEST"
                        ),
                stages
        );
        assertTrue(output
                .getOut()
                .contains("adopted=false"));
    }

    @Test
    @DisplayName("필수 문서 실패가 있으면 Build 행 없이 입력 보류")
    void incompleteRunWritesNoBuild() {

        Bundle bundle = upload(CollectedRunFixtures
                .write(CollectedRunFixtures
                        .parts(List
                                .of(
                                        new Document(
                                                "reference.html",
                                                "REFERENCE",
                                                true,
                                                true
                                        ),
                                        new Document(
                                                "f16-sections-tabs-table-links.html",
                                                "REFERENCE",
                                                true,
                                                false
                                        )
                                ))));

        assertThrows(
                CollectedRunIncompleteException.class,
                () -> facade
                        .process(processRequest(bundle))
        );
        assertEquals(
                0,
                jdbcClient
                        .sql("SELECT count(*) FROM pipeline.builds")
                        .query(Integer.class)
                        .single()
        );
    }

    // 조회 결과 첫 열의 글 목록
    private static List<String> texts(
            Connection connection,
            String sql
    ) throws SQLException {

        List<String> texts = new ArrayList<>();

        try (PreparedStatement statement = connection
                .prepareStatement(sql); ResultSet rows = statement
                        .executeQuery()) {
            while (rows
                    .next()) {
                texts
                        .add(rows
                                .getString(1));
            }
        }

        return texts;
    }

    // 시험마다 비운 Build 표의 유일한 행
    private Map<String, Object> buildRow() {

        return jdbcClient
                .sql("SELECT build_id, status, failure_reason, publication_sequence, pack_object_key FROM pipeline.builds")
                .query()
                .singleRow();
    }

    // 시험 bucket에서 접두어 아래 object key, 이름 순
    private List<String> keys(String prefix) {

        return s3Client
                .listObjectsV2(ListObjectsV2Request
                        .builder()
                        .bucket(S3MockTestConfiguration.BUCKET)
                        .prefix(prefix)
                        .build())
                .contents()
                .stream()
                .map(S3Object::key)
                .sorted()
                .toList();
    }

    // Pack 옆 보고 JSON
    private JsonNode report(String packObjectKey) {

        return JsonMapper
                .builder()
                .build()
                .readTree(object(packObjectKey + LegalGateService.REPORT_SUFFIX));
    }

    // 시험 bucket 객체 하나의 bytes
    private byte[] object(String key) {

        return s3Client
                .getObjectAsBytes(GetObjectRequest
                        .builder()
                        .bucket(S3MockTestConfiguration.BUCKET)
                        .key(key)
                        .build())
                .asByteArray();
    }

    // 묶음을 S3에 올려 processRequest로 처리한 뒤 그 Build의 결과
    private BuildResult process(Bundle bundle) {

        UUID buildId = facade
                .process(processRequest(upload(bundle)))
                .projectionResults()
                .getFirst()
                .buildId();

        return facade
                .export(buildId);
    }

    // 현재 처리 설정 hash와 첫 발행 번호의 processRequest
    private static String processRequest(Bundle bundle) {

        return CollectedRunFixtures
                .processRequest(
                        bundle,
                        BuildFixtures
                                .currentHash(),
                        0
                );
    }

    // 묶음의 객체를 모두 S3에 올리고 묶음 그대로 반환
    private Bundle upload(Bundle bundle) {

        for (Map.Entry<String, byte[]> object : bundle
                .objects()
                .entrySet()) {
            s3Client
                    .putObject(
                            PutObjectRequest
                                    .builder()
                                    .bucket(S3MockTestConfiguration.BUCKET)
                                    .key(object
                                            .getKey())
                                    .build(),
                            RequestBody
                                    .fromBytes(object
                                            .getValue())
                    );
        }

        return bundle;
    }
}
