package io.github.kangwooju.doclens.maintenance;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.maintenance.testsupport.BatchFixture;
import io.github.kangwooju.doclens.maintenance.testsupport.CliProcess;
import io.github.kangwooju.doclens.maintenance.testsupport.CliResult;
import io.github.kangwooju.doclens.maintenance.testsupport.MaintenanceSetup;
import io.github.kangwooju.doclens.maintenance.testsupport.PostgresCluster;
import io.github.kangwooju.doclens.maintenance.testsupport.RecoveryLanding;

@DisplayName("status 파일 모드")
class StatusFileCommandTests {

    // 보고 날짜와 창 일수, 측정과 같은 값
    private static final LocalDate REPORT_DATE = LocalDate
            .parse("2026-11-30");

    private static final int WINDOW_DAYS = 3650;

    // kill 시험의 착지 시도 상한
    private static final int ATTEMPTS = 5;

    // kill 시험 영수증 수와 kill 기준 줄 수
    private static final int KILL_ROWS = 50_000;

    private static final int KILL_LINES = 10_000;

    private static final long POLL_MILLIS = 5;

    private static final Duration TERMINATE_DEADLINE = Duration
            .ofSeconds(10);

    // 명세의 창, [보고 다음 날 00:00Z - 3650일, 보고 다음 날 00:00Z)
    private static final Instant WINDOW_FROM = Instant
            .parse("2016-12-03T00:00:00Z");

    private static final Instant WINDOW_TO = Instant
            .parse("2026-12-01T00:00:00Z");

    // 출력 파일 이름 앞부분
    private static final String BASE_NAME = "status-2026-11-30-3650";

    // 영수증 2,500개와 창 경계 Build 세 개, 마지막 page는 일부만 참
    private static final BatchFixture SMALL = BatchFixture
            .generate(
                    400,
                    125
            )
            .withEdges(
                    WINDOW_FROM,
                    WINDOW_TO
            );

    private static PostgresCluster cluster;

    @TempDir
    Path out;

    // migrate와 작은 fixture 적재까지 마친 클러스터
    @BeforeAll
    static void start() {

        cluster = migratedWith(SMALL);
    }

    // 클러스터 종료
    @AfterAll
    static void stop() {

        cluster
                .close();
    }

    @Test
    @DisplayName("창 경계 포함 2,504줄 보고가 독립 기대 파일과 바이트 단위로 같고 .part는 남지 않음")
    void writesExpectedReport() throws IOException {

        CliResult result = runStatus(
                cluster,
                out
        );

        assertEquals(
                0,
                result
                        .exitCode(),
                result::describe
        );
        assertTrue(
                result
                        .stderr()
                        .contains(CliProcess.READY_MARK + "status"),
                result::describe
        );
        assertEquals(
                finalFile(out)
                        .toString(),
                result
                        .json()
                        .get("file")
                        .asString()
        );

        byte[] expected = SMALL
                .expectedReport(
                        WINDOW_FROM,
                        WINDOW_TO
                );
        assertEquals(
                2_504,
                lines(expected)
        );
        assertArrayEquals(
                expected,
                Files
                        .readAllBytes(finalFile(out))
        );
        assertFalse(Files
                .exists(partFile(out)));
    }

    @Test
    @DisplayName("50,000행 보고를 10,000줄 이후 SIGKILL한 뒤 다른 --out은 거절, 재실행은 recover 뒤 commit 다음 행부터 이어 써서 기대 파일과 같음")
    void rerunAfterKillGivesSameBytes() throws Exception {

        BatchFixture fixture = BatchFixture
                .generate(
                        KILL_ROWS / 5,
                        0
                );
        byte[] expected = fixture
                .expectedReport(
                        WINDOW_FROM,
                        WINDOW_TO
                );

        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            Path attemptOut = out
                    .resolve("attempt-" + attempt);

            try (PostgresCluster killed = migratedWith(fixture)) {
                CliProcess cli = CliProcess
                        .start(
                                env(killed),
                                arguments(attemptOut)
                        );
                boolean reached = awaitLines(
                        cli,
                        partFile(attemptOut)
                );
                cli
                        .kill();
                RecoveryLanding
                        .terminateCliBackends(
                                killed,
                                TERMINATE_DEADLINE
                        );
                long linesAtKill = Files
                        .exists(partFile(attemptOut)) ? lines(Files
                                .readAllBytes(partFile(attemptOut))) : 0;

                // 착지 실패만 재시도, 재실행 결과의 불일치는 바로 실패
                if (!reached || Files
                        .exists(finalFile(attemptOut)) || linesAtKill < KILL_LINES || linesAtKill >= KILL_ROWS) {
                    continue;
                }

                long committed = Long
                        .parseLong(killed
                                .single(
                                        PostgresCluster.DATABASE,
                                        "SELECT write_count FROM batch.batch_step_execution WHERE step_name = 'statusStep'"
                                ));
                CliResult otherOut = runStatus(
                        killed,
                        out
                                .resolve("other-" + attempt)
                );

                assertEquals(
                        2,
                        otherOut
                                .exitCode(),
                        otherOut::describe
                );

                CliResult rerun = runStatus(
                        killed,
                        attemptOut
                );

                assertEquals(
                        0,
                        rerun
                                .exitCode(),
                        rerun::describe
                );
                assertArrayEquals(
                        expected,
                        Files
                                .readAllBytes(finalFile(attemptOut))
                );
                assertFalse(Files
                        .exists(partFile(attemptOut)));
                assertTrue(
                        committed < KILL_ROWS,
                        "committed " + committed
                );
                assertTrue(
                        rerun
                                .stderr()
                                .contains("stage=RECOVER"),
                        rerun::describe
                );

                // 재시작 실행은 commit된 행 다음부터만 읽고 씀
                assertEquals(
                        (KILL_ROWS - committed) + "," + (KILL_ROWS - committed),
                        killed
                                .single(
                                        PostgresCluster.DATABASE,
                                        "SELECT read_count || ',' || write_count FROM batch.batch_step_execution WHERE step_name = 'statusStep' ORDER BY step_execution_id DESC LIMIT 1"
                                )
                );
                assertEquals(
                        "FAILED,COMPLETED",
                        killed
                                .single(
                                        PostgresCluster.DATABASE,
                                        "SELECT string_agg(status, ',' ORDER BY job_execution_id) FROM batch.batch_job_execution"
                                )
                );
                assertEquals(
                        "FAILED,COMPLETED",
                        killed
                                .single(
                                        PostgresCluster.DATABASE,
                                        "SELECT string_agg(status, ',' ORDER BY step_execution_id) FROM batch.batch_step_execution WHERE step_name = 'statusStep'"
                                )
                );

                return;
            }
        }

        fail("kill did not land between " + KILL_LINES + " and " + KILL_ROWS + " lines in " + ATTEMPTS + " attempts");
    }

    @Test
    @DisplayName("날짜 누락, 모드 혼용, 잘못된 날짜는 종료 코드 2")
    void usageErrorsExitTwo() {

        assertExit(
                2,
                "status",
                "--window-days=3650",
                "--out=" + out
        );
        assertExit(
                2,
                "status",
                "--report-date=2026-11-30",
                "--window-days=3650",
                "--days=7",
                "--out=" + out
        );
        assertExit(
                2,
                "status",
                "--report-date=2026-11-31",
                "--window-days=3650",
                "--out=" + out
        );
        assertExit(
                2,
                "status",
                "--report-date=2026-11-30",
                "--window-days=3650"
        );
    }

    @Test
    @DisplayName("완성 파일이 이미 있으면 건드리지 않고 종료 코드 0")
    void existingFinalFileIsReused() throws IOException {

        Files
                .writeString(
                        finalFile(out),
                        "kept\n"
                );

        CliResult result = runStatus(
                cluster,
                out
        );

        assertEquals(
                0,
                result
                        .exitCode(),
                result::describe
        );
        assertEquals(
                "kept\n",
                Files
                        .readString(finalFile(out))
        );
        assertTrue(
                result
                        .stderr()
                        .contains("status reused=true"),
                result::describe
        );
    }

    // 새 클러스터에 migrate 뒤 fixture 적재
    private static PostgresCluster migratedWith(BatchFixture fixture) {

        PostgresCluster started = PostgresCluster
                .start();
        MaintenanceSetup
                .migrate(started);

        try (Connection connection = started
                .connect(PostgresCluster.DATABASE)) {
            fixture
                    .load(connection);
        } catch (Exception exception) {
            started
                    .close();
            throw new IllegalStateException(
                    "fixture load failed",
                    exception
            );
        }

        return started;
    }

    // 파일 모드 status 실행 환경, Spring Batch arm 역할
    private static Map<String, String> env(PostgresCluster target) {

        return target
                .batchEnv();
    }

    // 보고 날짜, 창 일수, 출력 폴더 인자
    private static String[] arguments(Path directory) {

        return new String[] {
                "status",
                "--report-date=" + REPORT_DATE,
                "--window-days=" + WINDOW_DAYS,
                "--out=" + directory
        };
    }

    // 파일 모드 status 한 번 실행
    private static CliResult runStatus(
            PostgresCluster target,
            Path directory
    ) {

        return CliProcess
                .run(
                        env(target),
                        arguments(directory)
                );
    }

    // 공용 클러스터로 실행한 종료 코드 확인
    private static void assertExit(
            int expected,
            String... args
    ) {

        CliResult result = CliProcess
                .run(
                        env(cluster),
                        args
                );

        assertEquals(
                expected,
                result
                        .exitCode(),
                result::describe
        );
    }

    // CLI가 살아 있는 동안 .part 줄 수가 기준에 닿을 때까지 증분으로 셈, 닿으면 참
    private static boolean awaitLines(
            CliProcess cli,
            Path part
    ) throws IOException, InterruptedException {

        long lines = 0;
        long position = 0;
        ByteBuffer buffer = ByteBuffer
                .allocate(1 << 16);

        while (cli
                .alive()) {
            if (Files
                    .exists(part)) {
                try (FileChannel channel = FileChannel
                        .open(
                                part,
                                StandardOpenOption.READ
                        )) {
                    channel
                            .position(position);

                    while (channel
                            .read(buffer) > 0) {
                        buffer
                                .flip();

                        while (buffer
                                .hasRemaining()) {
                            if (buffer
                                    .get() == '\n') {
                                lines++;
                            }
                        }

                        position += buffer
                                .limit();
                        buffer
                                .clear();
                    }
                }

                if (lines >= KILL_LINES) {
                    return true;
                }
            }

            Thread
                    .sleep(POLL_MILLIS);
        }

        return false;
    }

    // LF 수
    private static long lines(byte[] bytes) {

        long count = 0;

        for (byte value : bytes) {
            if (value == '\n') {
                count++;
            }
        }

        return count;
    }

    // 출력 폴더의 .part 파일
    private static Path partFile(Path directory) {

        return directory
                .toAbsolutePath()
                .normalize()
                .resolve(BASE_NAME + ".part");
    }

    // 출력 폴더의 완성 파일
    private static Path finalFile(Path directory) {

        return directory
                .toAbsolutePath()
                .normalize()
                .resolve(BASE_NAME + ".tsv");
    }
}
