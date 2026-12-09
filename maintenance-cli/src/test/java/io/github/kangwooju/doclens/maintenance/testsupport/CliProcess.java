package io.github.kangwooju.doclens.maintenance.testsupport;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 후보 CLI jar를 자식 프로세스로 실행, stdout 전체와 stderr의 ready 줄 시각 기록
 * 시작 시간은 프로세스 시작부터 ready 줄, 작업 시간은 ready 줄부터 종료
 */
public final class CliProcess {

    /** 명령이 작업 직전에 stderr로 남기는 표시 */
    public static final String READY_MARK = "ready command=";

    private final Process process;

    private final long startNanos;

    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();

    private final StringBuilder stderr = new StringBuilder();

    private final Thread stdoutReader;

    private final Thread stderrReader;

    private volatile long readyNanos;

    // 시작한 프로세스와 두 출력 읽기 스레드
    private CliProcess(
            Process process,
            long startNanos
    ) {

        this.process = process;
        this.startNanos = startNanos;
        this.stdoutReader = Thread
                .ofPlatform()
                .daemon()
                .start(this::readStdout);
        this.stderrReader = Thread
                .ofPlatform()
                .daemon()
                .start(this::readStderr);
    }

    /** 고정 JVM 시간대와 locale로 CLI 시작, 부모의 DOCLENS_와 AWS_ 변수는 넘기지 않음 */
    public static CliProcess start(
            Map<String, String> env,
            String... args
    ) {

        List<String> command = new ArrayList<>();
        command
                .add(ProcessHandle
                        .current()
                        .info()
                        .command()
                        .orElse("java"));
        command
                .addAll(List
                        .of(
                                "-Duser.timezone=UTC",
                                "-Duser.language=en",
                                "-Duser.country=US",
                                "-jar",
                                RepoFiles
                                        .cliJar()
                                        .toString()
                        ));
        command
                .addAll(List
                        .of(args));

        ProcessBuilder builder = new ProcessBuilder(command);
        builder
                .environment()
                .keySet()
                .removeIf(key -> key
                        .startsWith("DOCLENS_")
                        || key
                                .startsWith("AWS_")
                        || key
                                .equals("JAVA_TOOL_OPTIONS"));
        builder
                .environment()
                .putAll(env);

        try {
            long startNanos = System
                    .nanoTime();

            return new CliProcess(
                    builder
                            .start(),
                    startNanos
            );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 시작해서 끝날 때까지 기다린 결과 */
    public static CliResult run(
            Map<String, String> env,
            String... args
    ) {

        return start(
                env,
                args
        )
                .await(Duration
                        .ofSeconds(120));
    }

    /** 프로세스 ID */
    public long pid() {

        return process
                .pid();
    }

    /** 프로세스가 아직 살아 있는지 여부 */
    public boolean alive() {

        return process
                .isAlive();
    }

    /** ready 줄을 이미 남겼는지 여부 */
    public boolean ready() {

        return readyNanos != 0;
    }

    /** 종료까지 기다린 결과, 시간 초과면 강제 종료 뒤 IllegalStateException */
    public CliResult await(Duration timeout) {

        try {
            if (!process
                    .waitFor(
                            timeout
                                    .toMillis(),
                            TimeUnit.MILLISECONDS
                    )) {
                kill();
                throw new IllegalStateException("CLI did not exit within " + timeout + ", stderr: " + stderr());
            }

            long endNanos = System
                    .nanoTime();
            stdoutReader
                    .join();
            stderrReader
                    .join();
            long ready = readyNanos == 0 ? endNanos : readyNanos;

            return new CliResult(
                    process
                            .exitValue(),
                    stdout
                            .toString(StandardCharsets.UTF_8),
                    stderr(),
                    TimeUnit.NANOSECONDS
                            .toMillis(ready - startNanos),
                    TimeUnit.NANOSECONDS
                            .toMillis(endNanos - ready)
            );
        } catch (InterruptedException exception) {
            Thread
                    .currentThread()
                    .interrupt();
            throw new IllegalStateException(
                    "interrupted while waiting for the CLI",
                    exception
            );
        }
    }

    /** SIGKILL 전송과 종료 대기 */
    public void kill() {

        process
                .destroyForcibly();

        try {
            process
                    .waitFor();
        } catch (InterruptedException exception) {
            Thread
                    .currentThread()
                    .interrupt();
        }
    }

    /** 지금까지 모은 stderr */
    public String stderr() {

        synchronized (stderr) {
            return stderr
                    .toString();
        }
    }

    // stdout 전체 복사
    private void readStdout() {

        try {
            process
                    .getInputStream()
                    .transferTo(stdout);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    // stderr 줄 단위 복사와 첫 ready 줄 시각 기록
    private void readStderr() {

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process
                        .getErrorStream(),
                StandardCharsets.UTF_8
        ))) {
            String line;

            while ((line = reader
                    .readLine()) != null) {
                if (readyNanos == 0 && line
                        .contains(READY_MARK)) {
                    readyNanos = System
                            .nanoTime();
                }

                synchronized (stderr) {
                    stderr
                            .append(line)
                            .append('\n');
                }
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
