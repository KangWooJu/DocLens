package io.github.kangwooju.doclens.maintenance.runner;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.maintenance.dto.AclReport;
import io.github.kangwooju.doclens.maintenance.dto.CommandOutcome;
import io.github.kangwooju.doclens.maintenance.dto.DrillReport;
import io.github.kangwooju.doclens.maintenance.dto.Invocation;
import io.github.kangwooju.doclens.maintenance.dto.S3Report;
import io.github.kangwooju.doclens.maintenance.dto.StatusFileRequest;
import io.github.kangwooju.doclens.maintenance.exception.UsageException;
import io.github.kangwooju.doclens.maintenance.service.AclCheckService;
import io.github.kangwooju.doclens.maintenance.service.DrillCompareService;
import io.github.kangwooju.doclens.maintenance.service.MigrateService;
import io.github.kangwooju.doclens.maintenance.service.StatusFileService;
import io.github.kangwooju.doclens.maintenance.service.StatusService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.json.JsonMapper;

/**
 * 명령 하나 실행, 결과 JSON 한 문서를 stdout에 쓰고 종료 코드를 보관
 * 0 성공, 1 불일치, 2 사용법 오류, 3 실패
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CommandRunner implements ApplicationRunner, ExitCodeGenerator {

    private static final int MISMATCH = 1;

    private static final int USAGE = 2;

    private static final int FAILURE = 3;

    // status 파일 모드 전용 옵션
    private static final List<String> FILE_OPTIONS = List
            .of(
                    "report-date",
                    "window-days"
            );

    // status JSON 모드 전용 옵션
    private static final List<String> JSON_OPTIONS = List
            .of(
                    "as-of",
                    "days",
                    "page-size"
            );

    private final MigrateService migrateService;

    private final StatusService statusService;

    private final StatusFileService statusFileService;

    private final DrillCompareService drillCompareService;

    private final AclCheckService aclCheckService;

    private final JsonMapper jsonMapper;

    private final AtomicInteger exitCode = new AtomicInteger();

    /** 인자 검사, ready 기록, 작업, 출력 */
    @Override
    public void run(ApplicationArguments arguments) {

        try {
            Invocation invocation = Invocation
                    .of(
                            arguments
                                    .getNonOptionArgs(),
                            options(arguments)
                    );
            Supplier<CommandOutcome> work = prepare(invocation);
            log
                    .info(
                            "ready command={}",
                            invocation
                                    .command()
                    );
            CommandOutcome outcome = work
                    .get();
            System.out
                    .println(jsonMapper
                            .writeValueAsString(outcome
                                    .report()));
            System.out
                    .flush();
            exitCode
                    .set(outcome
                            .match() ? 0 : MISMATCH);
        } catch (UsageException exception) {
            System.err
                    .println("usage error: " + exception
                            .getMessage());
            exitCode
                    .set(USAGE);
        } catch (RuntimeException exception) {
            log
                    .error(
                            "command failed",
                            exception
                    );
            exitCode
                    .set(FAILURE);
        }
    }

    /** 보관한 종료 코드 */
    @Override
    public int getExitCode() {

        return exitCode
                .get();
    }

    // 옵션 이름별 값 목록
    private static Map<String, List<String>> options(ApplicationArguments arguments) {

        Map<String, List<String>> options = new HashMap<>();
        arguments
                .getOptionNames()
                .forEach(name -> options
                        .put(
                                name,
                                arguments
                                        .getOptionValues(name)
                        ));

        return options;
    }

    // status 파일 모드 값, JSON 모드 옵션과 섞이면 UsageException
    private static StatusFileRequest statusFileRequest(Invocation invocation) {

        for (String name : JSON_OPTIONS) {
            if (invocation
                    .has(name)) {
                throw new UsageException("--" + name + " cannot be combined with --out");
            }
        }

        LocalDate reportDate = invocation
                .date("report-date");
        invocation
                .required("window-days");
        int windowDays = invocation
                .number(
                        "window-days",
                        0,
                        1,
                        36_500
                );

        return new StatusFileRequest(
                reportDate,
                windowDays,
                Path
                        .of(invocation
                                .required("out"))
                        .toAbsolutePath()
                        .normalize()
        );
    }

    // 명령별 값 검사 뒤 작업, 검사 실패는 UsageException
    private Supplier<CommandOutcome> prepare(Invocation invocation) {

        return switch (invocation
                .command()) {
            case "migrate" -> {
                Path release = migrateService
                        .release(invocation
                                .required("release"));

                yield () -> new CommandOutcome(
                        migrateService
                                .migrate(release),
                        true
                );
            }
            case "status" -> {
                if (invocation
                        .has("out")) {
                    StatusFileRequest request = statusFileRequest(invocation);

                    yield () -> new CommandOutcome(
                            statusFileService
                                    .write(request),
                            true
                    );
                }

                for (String name : FILE_OPTIONS) {
                    if (invocation
                            .has(name)) {
                        throw new UsageException("--" + name + " needs --out");
                    }
                }

                Instant asOf = invocation
                        .instant(
                                "as-of",
                                Instant
                                        .now()
                        );
                int days = invocation
                        .number(
                                "days",
                                7,
                                1,
                                3650
                        );
                int pageSize = invocation
                        .number(
                                "page-size",
                                500,
                                1,
                                10_000
                        );

                yield () -> new CommandOutcome(
                        statusService
                                .status(
                                        asOf,
                                        days,
                                        pageSize
                                ),
                        true
                );
            }
            case "drill compare" -> {
                String mode = invocation
                        .choice(
                                "mode",
                                Set
                                        .of(
                                                "drill",
                                                "s3"
                                        )
                        );
                Path out = Path
                        .of(invocation
                                .required("out"));

                yield mode
                        .equals("drill") ? () -> {
                            DrillReport report = drillCompareService
                                    .drill(out);

                            return new CommandOutcome(
                                    report,
                                    report
                                            .match()
                            );
                        } : () -> {
                            S3Report report = drillCompareService
                                    .s3(out);

                            return new CommandOutcome(
                                    report,
                                    report
                                            .match()
                            );
                        };
            }
            default -> () -> {
                AclReport report = aclCheckService
                        .check();

                return new CommandOutcome(
                        report,
                        report
                                .match()
                );
            };
        };
    }
}
