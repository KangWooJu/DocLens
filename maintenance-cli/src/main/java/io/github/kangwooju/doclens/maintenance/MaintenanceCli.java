package io.github.kangwooju.doclens.maintenance;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import javax.sql.DataSource;

import io.github.kangwooju.doclens.maintenance.config.DataSources;
import io.github.kangwooju.doclens.maintenance.config.Settings;
import io.github.kangwooju.doclens.maintenance.dto.AclReport;
import io.github.kangwooju.doclens.maintenance.dto.CommandOutcome;
import io.github.kangwooju.doclens.maintenance.dto.DrillReport;
import io.github.kangwooju.doclens.maintenance.dto.Invocation;
import io.github.kangwooju.doclens.maintenance.dto.S3Report;
import io.github.kangwooju.doclens.maintenance.exception.UsageException;
import io.github.kangwooju.doclens.maintenance.helper.Json;
import io.github.kangwooju.doclens.maintenance.repository.AclRepository;
import io.github.kangwooju.doclens.maintenance.repository.StatusRepository;
import io.github.kangwooju.doclens.maintenance.service.AclCheckService;
import io.github.kangwooju.doclens.maintenance.service.DrillCompareService;
import io.github.kangwooju.doclens.maintenance.service.MigrateService;
import io.github.kangwooju.doclens.maintenance.service.StatusService;

/**
 * 프레임워크 없는 진입점, 명령 하나 실행 뒤 결과 JSON 한 문서를 stdout에 씀
 * 0 성공, 1 불일치, 2 사용법 오류, 3 실패
 */
public final class MaintenanceCli {

    private static final System.Logger LOG = System
            .getLogger(MaintenanceCli.class
                    .getName());

    private static final int MISMATCH = 1;

    private static final int USAGE = 2;

    private static final int FAILURE = 3;

    // 인스턴스 없음
    private MaintenanceCli() {
    }

    /** 명령 하나 실행 뒤 그 종료 코드로 끝냄 */
    public static void main(String[] args) {

        System
                .exit(run(
                        args,
                        Settings
                                .from(System
                                        .getenv())
                ));
    }

    // 인자 검사, ready 기록, 작업, 출력, 종료 코드
    private static int run(
            String[] args,
            Settings settings
    ) {

        try {
            Invocation invocation = parse(args);
            Callable<CommandOutcome> work = prepare(
                    invocation,
                    settings
            );
            LOG
                    .log(
                            System.Logger.Level.INFO,
                            "ready command=" + invocation
                                    .command()
                    );
            CommandOutcome outcome = work
                    .call();
            System.out
                    .println(Json.MAPPER
                            .writeValueAsString(outcome
                                    .report()));
            System.out
                    .flush();

            return outcome
                    .match() ? 0 : MISMATCH;
        } catch (UsageException exception) {
            System.err
                    .println("usage error: " + exception
                            .getMessage());

            return USAGE;
        } catch (Exception exception) {
            LOG
                    .log(
                            System.Logger.Level.ERROR,
                            "command failed",
                            exception
                    );

            return FAILURE;
        }
    }

    // --이름=값은 옵션, 나머지는 명령 단어
    private static Invocation parse(String[] args) {

        List<String> words = new ArrayList<>();
        Map<String, List<String>> options = new HashMap<>();

        for (String arg : args) {
            if (!arg
                    .startsWith("--")) {
                words
                        .add(arg);
                continue;
            }

            int equals = arg
                    .indexOf('=');
            String name = equals < 0 ? arg
                    .substring(2) : arg
                            .substring(
                                    2,
                                    equals
                            );
            List<String> values = options
                    .computeIfAbsent(
                            name,
                            key -> new ArrayList<>()
                    );

            if (equals >= 0) {
                values
                        .add(arg
                                .substring(equals + 1));
            }
        }

        return Invocation
                .of(
                        words,
                        options
                );
    }

    // 명령별 값 검사 뒤 작업, 검사 실패는 UsageException
    private static Callable<CommandOutcome> prepare(
            Invocation invocation,
            Settings settings
    ) {

        return switch (invocation
                .command()) {
            case "migrate" -> {
                Path release = MigrateService
                        .release(invocation
                                .required("release"));

                yield () -> new CommandOutcome(
                        new MigrateService(DataSources
                                .create(
                                        settings
                                                .dbUrl(),
                                        settings
                                                .dbUser(),
                                        settings
                                                .dbPassword()
                                ))
                                .migrate(release),
                        true
                );
            }
            case "status" -> {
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

                yield () -> {
                    try (Connection connection = connect(settings)) {
                        return new CommandOutcome(
                                new StatusService(new StatusRepository(connection))
                                        .status(
                                                asOf,
                                                days,
                                                pageSize
                                        ),
                                true
                        );
                    }
                };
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
                DrillCompareService service = new DrillCompareService(settings);

                yield mode
                        .equals("drill") ? () -> {
                            DrillReport report = service
                                    .drill(out);

                            return new CommandOutcome(
                                    report,
                                    report
                                            .match()
                            );
                        } : () -> {
                            S3Report report = service
                                    .s3(out);

                            return new CommandOutcome(
                                    report,
                                    report
                                            .match()
                            );
                        };
            }
            default -> () -> {
                try (Connection connection = connect(settings)) {
                    AclReport report = new AclCheckService(new AclRepository(connection))
                            .check();

                    return new CommandOutcome(
                            report,
                            report
                                    .match()
                    );
                }
            };
        };
    }

    // 설정 사용자로 연결 하나
    private static Connection connect(Settings settings) throws SQLException {

        DataSource dataSource = DataSources
                .create(
                        settings
                                .dbUrl(),
                        settings
                                .dbUser(),
                        settings
                                .dbPassword()
                );

        return dataSource
                .getConnection();
    }
}
