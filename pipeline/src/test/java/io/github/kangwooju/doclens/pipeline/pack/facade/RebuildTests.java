package io.github.kangwooju.doclens.pipeline.pack.facade;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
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
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.testsupport.CollectedRunFixtures;
import io.github.kangwooju.doclens.testsupport.PackRequestFixtures;
import io.github.kangwooju.doclens.testsupport.PostgresTestConfiguration;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("원본 하나가 바뀌고 하나가 registry 목록에서 빠진 다음 snapshot의 Build")
class RebuildTests {

    // 바꾸는 원본의 fixture
    private static final String CHANGED_FIXTURE = "reference.html";

    // registry 목록에서 빼는 원본의 fixture
    private static final String REMOVED_FIXTURE = "f16-sections-tabs-table-links.html";

    @TempDir
    static Path objectRoot;

    @Autowired
    private PackBuildFacade facade;

    @Autowired
    private JdbcClient jdbcClient;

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

    // 시험마다 Build 표 비우고 첫 snapshot 원본 쓰기
    @BeforeEach
    void prepare() {

        jdbcClient
                .sql("TRUNCATE pipeline.builds CASCADE")
                .update();

        for (SourceEntry source : PackRequestFixtures
                .sources()) {
            PackRequestFixtures
                    .writeRaw(
                            objectRoot,
                            source
                    );
        }
    }

    @Test
    @DisplayName("Build n+1 Pack은 바뀐 원본의 새 sha와 새 내용, 빠진 원본의 문서와 청크 없음, Build n 행과 Pack n bytes는 그대로, 차이 로그 한 줄")
    void rebuildsChangedSnapshot(CapturedOutput output) throws Exception {

        SourceEntry changed = source(CHANGED_FIXTURE);
        SourceEntry removed = source(REMOVED_FIXTURE);
        BuildResult first = facade
                .build(
                        request(
                                1,
                                PackRequestFixtures
                                        .sources()
                        ),
                        0L
                );
        Path firstPack = objectRoot
                .resolve(first
                        .pack()
                        .objectKey());
        byte[] firstBytes = Files
                .readAllBytes(firstPack);
        List<Map<String, Object>> firstRows = rows(first
                .buildId());
        List<String> removedChunks = texts(
                firstPack,
                "SELECT chunk_id FROM chunks WHERE document_id = '" + removed
                        .documentId() + "' ORDER BY chunk_id"
        );

        byte[] changedBytes = new String(
                PackRequestFixtures
                        .bytes(CHANGED_FIXTURE),
                StandardCharsets.UTF_8
        )
                .replace(
                        "Settings are read from",
                        "Settings are loaded from"
                )
                .getBytes(StandardCharsets.UTF_8);
        SourceEntry next = new SourceEntry(
                changed
                        .documentId(),
                changed
                        .documentType(),
                changed
                        .canonicalUrl(),
                changed
                        .originalUrl(),
                changed
                        .finalUrl(),
                "snap-2-" + CHANGED_FIXTURE,
                CollectedRunFixtures
                        .sha256(changedBytes),
                "raw/spring-boot/4.1.2/snap-2/" + CHANGED_FIXTURE
        );
        Path nextRaw = objectRoot
                .resolve(next
                        .rawObjectKey());
        Files
                .createDirectories(nextRaw
                        .getParent());
        Files
                .write(
                        nextRaw,
                        changedBytes
                );

        BuildResult second = facade
                .build(
                        request(
                                2,
                                List
                                        .of(next)
                        ),
                        1L
                );
        Path secondPack = objectRoot
                .resolve(second
                        .pack()
                        .objectKey());

        assertEquals(
                BuildStatus.SUCCEEDED,
                second
                        .status()
        );
        assertFalse(removedChunks
                .isEmpty());
        assertEquals(
                List
                        .of(next
                                .documentId() + " " + next
                                        .rawSha256()),
                texts(
                        secondPack,
                        "SELECT document_id || ' ' || raw_sha256 FROM documents"
                )
        );
        assertEquals(
                List
                        .of(),
                texts(
                        secondPack,
                        "SELECT chunk_id FROM chunks WHERE document_id <> '" + next
                                .documentId() + "'"
                )
        );
        assertTrue(texts(
                secondPack,
                "SELECT content FROM chunks"
        )
                .stream()
                .anyMatch(content -> content
                        .contains("Settings are loaded from")));
        assertArrayEquals(
                firstBytes,
                Files
                        .readAllBytes(firstPack)
        );
        assertEquals(
                firstRows,
                rows(first
                        .buildId())
        );
        assertTrue(output
                .getOut()
                .contains("snapshotDiff buildId=" + first
                        .buildId() + " previousBuildId=- added=2 removed=0 changed=0"));
        assertTrue(output
                .getOut()
                .contains("snapshotDiff buildId=" + second
                        .buildId() + " previousBuildId=" + first
                                .buildId() + " added=0 removed=1 changed=1 addedIds=[] removedIds=[" + removed
                                        .documentId() + "] changedIds=[" + changed
                                                .documentId() + "]"));
    }

    // fixture 하나의 첫 snapshot 원본
    private static SourceEntry source(String fixture) {

        return PackRequestFixtures
                .sources()
                .stream()
                .filter(source -> PackRequestFixtures
                        .fixtureOf(source)
                        .equals(fixture))
                .findFirst()
                .orElseThrow();
    }

    // run 번호로 runInputSnapshotHash만 다른 원본 목록의 요청
    private static BuildRequest request(
            int run,
            List<SourceEntry> sources
    ) {

        BuildRequest base = PackRequestFixtures
                .request(sources);

        return new BuildRequest(
                base
                        .project(),
                base
                        .exactVersion(),
                base
                        .applicability(),
                base
                        .inputScopeKey(),
                "sha256:" + Integer
                        .toString(run)
                        .repeat(64),
                base
                        .processingConfigHash(),
                base
                        .modelChecksum(),
                base
                        .sources(),
                base
                        .includes()
        );
    }

    // Build 행, 원본 행, 산출물 행 전체의 텍스트, 처리 뒤 바뀌지 않았는지 비교용
    private List<Map<String, Object>> rows(UUID buildId) {

        List<Map<String, Object>> rows = new ArrayList<>();

        for (String table : List
                .of(
                        "pipeline.builds",
                        "pipeline.build_sources",
                        "pipeline.document_artifacts"
                )) {
            rows
                    .addAll(jdbcClient
                            .sql("SELECT to_jsonb(t)::text AS row FROM " + table + " t WHERE build_id = ? ORDER BY 1")
                            .param(buildId)
                            .query()
                            .listOfRows());
        }

        return rows;
    }

    // Pack 파일 조회 결과 첫 열의 글 목록
    private static List<String> texts(
            Path pack,
            String sql
    ) throws Exception {

        try (PackReader reader = PackReader
                .open(pack)) {
            return reader
                    .query(connection -> column(
                            connection,
                            sql
                    ));
        }
    }

    // 조회 결과 첫 열의 글 목록
    private static List<String> column(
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
}
