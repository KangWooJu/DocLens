package io.github.kangwooju.doclens.pipeline.pack.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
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

import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.PackRecord;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildInputConflictException;
import io.github.kangwooju.doclens.pipeline.pack.exception.StageNondeterminismException;
import io.github.kangwooju.doclens.pipeline.pack.service.BuildService;
import io.github.kangwooju.doclens.pipeline.pack.service.PackExportService;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.testsupport.PackRequestFixtures;
import io.github.kangwooju.doclens.testsupport.PostgresTestConfiguration;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Spring Batch Job으로 도는 Build")
class BatchBuildTests {

    @TempDir
    static Path objectRoot;

    @Autowired
    private PackBuildFacade facade;

    @Autowired
    private JdbcClient jdbcClient;

    @MockitoSpyBean
    private BuildService buildService;

    @MockitoSpyBean
    private PackExportService packExportService;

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

    // 시험마다 표와 파일 비우고 원본 두 개 쓰기
    @BeforeEach
    void prepare() throws IOException {

        jdbcClient
                .sql("TRUNCATE pipeline.builds, batch.batch_job_instance CASCADE")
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

        for (SourceEntry source : sources()) {
            PackRequestFixtures
                    .writeRaw(
                            objectRoot,
                            source
                    );
        }
    }

    @Test
    @DisplayName("N2 성공한 Build 재전송은 Job 없이 같은 결과, 단계 로그는 START뿐")
    void resendOfSucceededBuildRunsNoJob(CapturedOutput output) {

        BuildResult first = facade
                .build(request());
        int logged = output
                .getOut()
                .length();
        BuildResult second = facade
                .build(request());

        assertEquals(
                BuildStatus.SUCCEEDED,
                second
                        .status()
        );
        assertEquals(
                first
                        .buildId(),
                second
                        .buildId()
        );
        assertEquals(
                List
                        .of("COMPLETED"),
                executionStatuses()
        );
        String resent = output
                .getOut()
                .substring(logged);
        assertTrue(resent
                .contains("stage=START"));
        assertFalse(resent
                .contains("stage=PARSE_CHUNK"));
        assertFalse(resent
                .contains("stage=PACK_WRITE"));
    }

    @Test
    @DisplayName("N3 원본이 없으면 Build는 RUNNING, Job은 FAILED, 원본을 채워 재전송하면 새 실행으로 성공")
    void missingSourceLeavesRunningAndResumes() throws IOException {

        SourceEntry missing = sources()
                .getFirst();
        Files
                .delete(raw(missing));

        BuildResult running = facade
                .build(request());

        assertEquals(
                BuildStatus.RUNNING,
                running
                        .status()
        );
        assertEquals(
                List
                        .of("FAILED"),
                executionStatuses()
        );

        PackRequestFixtures
                .writeRaw(
                        objectRoot,
                        missing
                );
        BuildResult resumed = facade
                .build(request());

        assertEquals(
                BuildStatus.SUCCEEDED,
                resumed
                        .status()
        );
        assertEquals(
                running
                        .buildId(),
                resumed
                        .buildId()
        );
        assertEquals(
                List
                        .of(
                                "FAILED",
                                "COMPLETED"
                        ),
                executionStatuses()
        );
    }

    @Test
    @DisplayName("N4 원본 hash가 다르면 Build FAILED와 Job COMPLETED, 재전송은 Job 없이 FAILED")
    void hashMismatchFailsBuildWithoutRetry() throws IOException {

        Files
                .writeString(
                        raw(sources()
                                .getFirst()),
                        "<html>changed</html>",
                        StandardCharsets.UTF_8
                );

        BuildResult failed = facade
                .build(request());
        BuildResult resent = facade
                .build(request());

        assertEquals(
                BuildStatus.FAILED,
                failed
                        .status()
        );
        assertTrue(failed
                .failureReason()
                .startsWith("raw bytes do not match rawSha256"));
        assertEquals(
                BuildStatus.FAILED,
                resent
                        .status()
        );
        assertEquals(
                List
                        .of("COMPLETED"),
                executionStatuses()
        );
    }

    @Test
    @DisplayName("N5 chunk Step 예외는 FatalStepExecutionException을 벗겨 원래 타입으로, 재전송하면 이어서 성공")
    void chunkFailureKeepsOriginalException() {

        doThrow(new StageNondeterminismException(
                "build",
                "document"
        ))
                .doCallRealMethod()
                .when(buildService)
                .saveArtifact(
                        any(UUID.class),
                        anyString(),
                        any()
                );

        assertThrows(
                StageNondeterminismException.class,
                () -> facade
                        .build(request())
        );

        BuildResult resumed = facade
                .build(request());

        assertEquals(
                BuildStatus.SUCCEEDED,
                resumed
                        .status()
        );
        assertEquals(
                List
                        .of(
                                "FAILED",
                                "COMPLETED"
                        ),
                executionStatuses()
        );
    }

    @Test
    @DisplayName("N5·N6(b) 업로드 실패는 같은 예외, Build는 SEALED, 재전송하면 게시된 Pack을 채택해 성공")
    void uploadFailureAdoptsPublishedPackOnResend(CapturedOutput output) {

        IllegalStateException transientFailure = new IllegalStateException("object store unavailable");
        doThrow(transientFailure)
                .doCallRealMethod()
                .when(packExportService)
                .upload(any(PackRecord.class));

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> facade
                        .build(request())
        );

        assertEquals(
                transientFailure,
                thrown
        );
        assertEquals(
                "SEALED",
                jdbcClient
                        .sql("SELECT status FROM pipeline.builds")
                        .query(String.class)
                        .single()
        );

        int logged = output
                .getOut()
                .length();
        BuildResult resumed = facade
                .build(request());

        assertEquals(
                BuildStatus.SUCCEEDED,
                resumed
                        .status()
        );
        assertTrue(output
                .getOut()
                .substring(logged)
                .contains("adopted=true"));
        assertEquals(
                List
                        .of(
                                "FAILED",
                                "COMPLETED"
                        ),
                executionStatuses()
        );
    }

    @Test
    @DisplayName("N6(a) 죽은 프로세스가 STARTED로 남긴 실행은 RECOVER로 정리한 뒤 새 실행으로 성공")
    void recoversStaleStartedExecution(CapturedOutput output) throws IOException {

        SourceEntry missing = sources()
                .getFirst();
        Files
                .delete(raw(missing));
        facade
                .build(request());
        // kill -9로 끝난 실행처럼 STARTED, 끝 시각 없음
        jdbcClient
                .sql("""
                        UPDATE batch.batch_job_execution
                        SET status = 'STARTED', exit_code = 'UNKNOWN', end_time = NULL
                        """)
                .update();
        jdbcClient
                .sql("""
                        UPDATE batch.batch_step_execution
                        SET status = 'STARTED', exit_code = 'EXECUTING', end_time = NULL
                        """)
                .update();
        PackRequestFixtures
                .writeRaw(
                        objectRoot,
                        missing
                );

        BuildResult resumed = facade
                .build(request());

        assertEquals(
                BuildStatus.SUCCEEDED,
                resumed
                        .status()
        );
        assertTrue(output
                .getOut()
                .contains("stage=RECOVER buildId=" + resumed
                        .buildId() + " end ms="));
        List<String> statuses = executionStatuses();
        assertEquals(
                2,
                statuses
                        .size()
        );
        assertFalse(statuses
                .contains("STARTED"));
        assertEquals(
                "COMPLETED",
                statuses
                        .getLast()
        );
    }

    @Test
    @DisplayName("N5 같은 job_key에 다른 원본이면 START에서 BuildInputConflictException, Job 실행은 그대로")
    void conflictingInputStopsAtStart() {

        facade
                .build(request());
        SourceEntry first = sources()
                .getFirst();
        SourceEntry changed = new SourceEntry(
                first
                        .documentId(),
                first
                        .documentType(),
                first
                        .canonicalUrl(),
                first
                        .originalUrl(),
                first
                        .finalUrl(),
                first
                        .sourceSnapshotId(),
                "sha256:" + "f"
                        .repeat(64),
                first
                        .rawObjectKey()
        );

        assertThrows(
                BuildInputConflictException.class,
                () -> facade
                        .build(PackRequestFixtures
                                .request(List
                                        .of(
                                                changed,
                                                sources()
                                                        .getLast()
                                        )))
        );
        assertEquals(
                List
                        .of("COMPLETED"),
                executionStatuses()
        );
    }

    @Test
    @DisplayName("N6(b) packWriteStep이 끝나고 upload 중 죽은 실행은 RECOVER 뒤 게시된 Pack을 채택해 성공")
    void recoversStaleExecutionAfterPackWrite(CapturedOutput output) {

        doThrow(new IllegalStateException("object store unavailable"))
                .doCallRealMethod()
                .when(packExportService)
                .upload(any(PackRecord.class));
        assertThrows(
                IllegalStateException.class,
                () -> facade
                        .build(request())
        );
        // kill -9로 끝난 실행처럼 STARTED, 끝난 Step은 COMPLETED 그대로
        jdbcClient
                .sql("""
                        UPDATE batch.batch_job_execution
                        SET status = 'STARTED', exit_code = 'UNKNOWN', end_time = NULL
                        """)
                .update();
        jdbcClient
                .sql("""
                        UPDATE batch.batch_step_execution
                        SET status = 'STARTED', exit_code = 'EXECUTING', end_time = NULL
                        WHERE step_name = 'uploadStep'
                        """)
                .update();

        int logged = output
                .getOut()
                .length();
        BuildResult resumed = facade
                .build(request());

        assertEquals(
                BuildStatus.SUCCEEDED,
                resumed
                        .status()
        );
        String resent = output
                .getOut()
                .substring(logged);
        assertTrue(resent
                .contains("stage=RECOVER"));
        assertTrue(resent
                .contains("adopted=true"));
        List<String> statuses = executionStatuses();
        assertFalse(statuses
                .contains("STARTED"));
        assertEquals(
                "COMPLETED",
                statuses
                        .getLast()
        );
    }

    // fixture 두 개의 원본
    private static List<SourceEntry> sources() {

        return PackRequestFixtures
                .sources();
    }

    // fixture 원본 두 개의 요청
    private static BuildRequest request() {

        return PackRequestFixtures
                .request(sources());
    }

    // 원본 하나의 raw 파일
    private static Path raw(SourceEntry source) {

        return objectRoot
                .resolve(source
                        .rawObjectKey());
    }

    // Job 실행 상태, 만든 순서
    private List<String> executionStatuses() {

        return jdbcClient
                .sql("SELECT status FROM batch.batch_job_execution ORDER BY job_execution_id")
                .query(String.class)
                .list();
    }
}
