package io.github.kangwooju.doclens.pipeline.pack.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.pipeline.collected.exception.CollectedRunIncompleteException;
import io.github.kangwooju.doclens.pipeline.pack.BuildFixtures;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalReport;
import io.github.kangwooju.doclens.pipeline.pack.policy.ProcessingConfigPolicy;
import io.github.kangwooju.doclens.pipeline.pack.service.LegalGateService;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.testsupport.CollectedRunFixtures;
import io.github.kangwooju.doclens.testsupport.CollectedRunFixtures.Bundle;
import io.github.kangwooju.doclens.testsupport.CollectedRunFixtures.Document;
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
    @DisplayName("합성 fixture readyRun을 processRequest로 처리하면 SUCCEEDED, Pack이 S3 packs 경로에 같은 checksum으로 있음")
    void buildsCollectedRun() {

        BuildResult result = process(CollectedRunFixtures
                .bundle());

        assertEquals(
                BuildStatus.SUCCEEDED,
                result
                        .status()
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
    }

    @Test
    @DisplayName("합성 git blob readyRun은 예시를 include로 읽어 AsciiDoc 두 쪽 Build SUCCEEDED, Pack에 인용과 include, xref 제목 준 쪽 기록")
    void buildsCollectedGitRun() throws Exception {

        BuildResult result = process(CollectedRunFixtures
                .write(CollectedRunFixtures
                        .gitParts(CollectedRunFixtures
                                .succeededGitDocuments())));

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
                                    ParseFixtures.RAW_ROOT + ParseFixtures.PAGES + "nested/deep.adoc 0",
                                    ParseFixtures.RAW_ROOT + ParseFixtures.PAGES + "sample.adoc 5"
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
                                    ParseFixtures.RAW_ROOT + ParseFixtures.PAGES + "nested/deep.adoc " + ParseFixtures.RAW_ROOT + ParseFixtures.PAGES + "sample.adoc",
                                    ParseFixtures.RAW_ROOT + ParseFixtures.PAGES + "sample.adoc -"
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
    @DisplayName("발행 관문 C1은 보고 전용, 원본 URL이 고정본 커밋과 달라도 발행하고 위반과 include 목록을 Pack 옆 보고 JSON에 남김")
    void reportsLegalGateWithoutBlocking() {

        BuildResult result = process(CollectedRunFixtures
                .write(CollectedRunFixtures
                        .gitParts(CollectedRunFixtures
                                .succeededGitDocuments())));

        assertEquals(
                BuildStatus.SUCCEEDED,
                result
                        .status()
        );

        JsonNode report = JsonMapper
                .builder()
                .build()
                .readTree(s3Client
                        .getObjectAsBytes(GetObjectRequest
                                .builder()
                                .bucket(S3MockTestConfiguration.BUCKET)
                                .key(result
                                        .pack()
                                        .objectKey() + LegalGateService.REPORT_SUFFIX)
                                .build())
                        .asByteArray());
        List<String> violations = new ArrayList<>();

        for (JsonNode violation : report
                .path("violations")) {
            violations
                    .add(violation
                            .asString());
        }

        assertEquals(
                "report",
                report
                        .path("mode")
                        .asString()
        );
        assertTrue(violations
                .stream()
                .anyMatch(violation -> violation
                        .startsWith("source url does not pin commit 634e6fd6bc2e475d745c0bdceb8e775864f7f2ec: " + ParseFixtures.RAW_ROOT)));
        assertTrue(violations
                .stream()
                .noneMatch(violation -> violation
                        .startsWith("pack_meta ")));
        assertTrue(report
                .path("includes")
                .size() > 0);

        for (JsonNode include : report
                .path("includes")) {
            assertTrue(include
                    .path("url")
                    .asString()
                    .startsWith(ParseFixtures.RAW_ROOT));
            assertTrue(include
                    .path("rawObjectKey")
                    .asString()
                    .startsWith("raw/spring-boot/4.1.2/"));
        }
    }

    @Test
    @DisplayName("발행 스크립트의 C1 읽기 전용 재검사는 Build 시점 보고와 위반, retainedNotices가 같고 원본 하나가 빠지면 읽지 못한 원본 위반 추가")
    void rechecksLegalGateReadOnly(@TempDir Path work) throws IOException {

        Bundle bundle = CollectedRunFixtures
                .write(CollectedRunFixtures
                        .gitParts(CollectedRunFixtures
                                .succeededGitDocuments()));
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
                .size() > 0);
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
    @DisplayName("processRequest Build는 단계 끝 로그를 요청 검증부터 발행 관문, manifest 게시까지 순서대로 남김, 새 Pack은 adopted=false")
    void logsStageTimings(CapturedOutput output) {

        process(CollectedRunFixtures
                .bundle());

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
                                "UPLOAD",
                                "MARK_SUCCEEDED",
                                "PRUNE",
                                "LEGAL_GATE",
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
