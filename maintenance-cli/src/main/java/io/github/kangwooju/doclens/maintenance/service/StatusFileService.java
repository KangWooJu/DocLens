package io.github.kangwooju.doclens.maintenance.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.maintenance.dto.StatusFileReport;
import io.github.kangwooju.doclens.maintenance.dto.StatusFileRequest;
import io.github.kangwooju.doclens.maintenance.dto.StatusRow;
import io.github.kangwooju.doclens.maintenance.helper.ReportFiles;
import io.github.kangwooju.doclens.maintenance.helper.StatusLineFormatter;
import io.github.kangwooju.doclens.maintenance.repository.StatusFileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * status 파일 모드, keyset page로 읽어 TSV 보고 파일 작성
 * .part를 비우고 첫 page부터 page마다 한 번에 쓴 뒤 이름 변경, 재실행은 처음부터 다시 씀
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StatusFileService {

    // SQL 파일의 LIMIT과 같은 page 크기
    private static final int PAGE_SIZE = 1_000;

    private final StatusFileRepository statusFileRepository;

    /** 보고 파일 작성, 완성 파일이 이미 있으면 그대로 둠 */
    public StatusFileReport write(StatusFileRequest request) {

        Path target = request
                .finalFile();
        StatusFileReport report = new StatusFileReport(
                "status",
                target
                        .toString()
        );

        if (Files
                .exists(target)) {
            log
                    .info("status reused=true");

            return report;
        }

        try {
            Files
                    .createDirectories(request
                            .out());

            try (FileChannel channel = FileChannel
                    .open(
                            request
                                    .partFile(),
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE
                    )) {
                writePages(
                        channel,
                        request
                                .windowFrom(),
                        request
                                .windowTo()
                );
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }

        ReportFiles
                .publish(
                        request
                                .partFile(),
                        target
                );

        return report;
    }

    // 마지막 page가 1,000행보다 적을 때까지 page마다 한 번 쓰기
    private void writePages(
            FileChannel channel,
            Instant from,
            Instant to
    ) throws IOException {

        List<StatusRow> page = statusFileRepository
                .firstPage(
                        from,
                        to
                );

        while (true) {
            write(
                    channel,
                    page
            );

            if (page
                    .size() < PAGE_SIZE) {
                return;
            }

            StatusRow last = page
                    .get(page
                            .size() - 1);
            page = statusFileRepository
                    .nextPage(
                            from,
                            to,
                            last
                                    .buildId(),
                            last
                                    .stage()
                    );
        }
    }

    // page 한 개의 줄을 FileChannel.write 한 번의 버퍼로 씀
    private static void write(
            FileChannel channel,
            List<StatusRow> page
    ) throws IOException {

        StringBuilder lines = new StringBuilder();
        page
                .forEach(row -> lines
                        .append(StatusLineFormatter
                                .format(row))
                        .append('\n'));
        ByteBuffer buffer = ByteBuffer
                .wrap(lines
                        .toString()
                        .getBytes(StandardCharsets.UTF_8));

        while (buffer
                .hasRemaining()) {
            channel
                    .write(buffer);
        }
    }
}
