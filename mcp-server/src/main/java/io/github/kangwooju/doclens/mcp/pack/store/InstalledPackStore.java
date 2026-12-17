package io.github.kangwooju.doclens.mcp.pack.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.pack.dto.PackEmbedding;
import io.github.kangwooju.doclens.core.pack.dto.PackInfo;
import io.github.kangwooju.doclens.core.pack.dto.PackVectors;
import io.github.kangwooju.doclens.core.pack.exception.PackValidationException;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.core.pack.support.PackFiles;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.mcp.dto.ServerIdentity;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 캐시에 설치된 Pack 탐색
 * packId마다 publication.json 발행 번호가 큰 Build부터 검증해 최대 두 Build만 열기
 * packId끼리는 병렬로 열고 결과는 packId 이름 순으로 합치기
 * 전체 검증을 통과한 파일은 Build 디렉터리에 sha256과 서버 버전 기록, 기록이 맞으면 다음 기동의 무거운 검사 생략
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InstalledPackStore {

    private static final int BUILDS_PER_PACK = 2;

    private static final String PUBLICATION_FILE = "publication.json";

    private static final String RECORD_FILE = "validated.json";

    private static final int MAX_SCAN_THREADS = 8;

    // 검증 기록을 믿는 정식 출시 버전, dev와 -SNAPSHOT 제외
    private static final Pattern RELEASE_VERSION = Pattern
            .compile("[0-9]+\\.[0-9]+\\.[0-9]+");

    private static final Pattern PACK_FILE_NAME = Pattern
            .compile("([0-9a-f]{64})\\.pack");

    private static final Pattern CHECKSUM = Pattern
            .compile("sha256:([0-9a-f]{64})");

    private static final JsonMapper JSON_MAPPER = JsonMapper
            .builder()
            .build();

    private final CacheDirectory cacheDirectory;

    private final ServerIdentity serverIdentity;

    /** 캐시의 설치 Pack을 훑어 연 스냅숏, 공개 전까지 호출자가 닫기 책임 */
    public PackSnapshot scan() {

        Path packsRoot = cacheDirectory
                .packs();
        Map<InstalledPack, PackReader> found = new LinkedHashMap<>();

        if (!Files
                .isDirectory(
                        packsRoot,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            return new PackSnapshot(found);
        }

        List<Future<Map<InstalledPack, PackReader>>> scans = new ArrayList<>();

        try {
            Path realRoot = realPath(packsRoot);
            List<Path> packDirectories = directories(packsRoot);

            // close()가 모든 작업 종료까지 대기
            try (ExecutorService executor = Executors
                    .newFixedThreadPool(
                            scanThreads(packDirectories
                                    .size()),
                            Thread
                                    .ofPlatform()
                                    .name(
                                            "pack-scan-",
                                            1
                                    )
                                    .factory()
                    )) {
                for (Path packDirectory : packDirectories) {
                    scans
                            .add(executor
                                    .submit(() -> scanAlone(
                                            realRoot,
                                            packDirectory
                                    )));
                }
            }

            for (int index = 0; index < packDirectories
                    .size(); index++) {
                merge(
                        realRoot,
                        packDirectories
                                .get(index),
                        result(scans
                                .get(index)),
                        found
                );
            }
        } catch (RuntimeException exception) {
            found
                    .values()
                    .forEach(PackReader::close);
            // 합치지 못한 작업의 Reader, 이미 닫은 Reader의 재닫기는 무해
            scans
                    .stream()
                    .filter(scan -> scan
                            .state() == Future.State.SUCCESS)
                    .forEach(scan -> scan
                            .resultNow()
                            .values()
                            .forEach(PackReader::close));

            throw exception;
        }

        log
                .info(
                        "installed packs: {}",
                        found
                                .size()
                );

        return new PackSnapshot(found);
    }

    /**
     * 한 번 훑은 설치 Pack 목록과 Reader 지도
     * 공개 뒤로 바뀌지 않음
     */
    public static final class PackSnapshot implements AutoCloseable {

        private final Map<InstalledPack, PackReader> readers;

        // scan()에서만 생성
        private PackSnapshot(Map<InstalledPack, PackReader> readers) {

            this.readers = Collections
                    .unmodifiableMap(readers);
        }

        /** 설치 Pack이 없는 빈 스냅숏 */
        public static PackSnapshot empty() {

            return new PackSnapshot(Map
                    .of());
        }

        /** 검증을 통과한 설치 Pack 목록 */
        public List<InstalledPack> installed() {

            return List
                    .copyOf(readers
                            .keySet());
        }

        /** 설치 Pack 하나의 Reader 연결로 조회 실행 */
        public <T> T read(
                InstalledPack pack,
                PackReader.Query<T> query
        ) throws SQLException {

            return reader(pack)
                    .query(query);
        }

        /** 설치 Pack 하나의 embedding 메타 요약, 벡터 없는 Pack이면 null */
        public PackEmbedding embedding(InstalledPack pack) {

            return reader(pack)
                    .info()
                    .embedding();
        }

        /** 설치 Pack 하나의 벡터 전체, 벡터 없는 Pack이면 IllegalStateException */
        public PackVectors vectors(InstalledPack pack) throws SQLException {

            return reader(pack)
                    .vectors();
        }

        // 설치 Pack 하나의 Reader, 없으면 IllegalArgumentException
        private PackReader reader(InstalledPack pack) {

            PackReader reader = readers
                    .get(pack);

            if (reader == null) {
                throw new IllegalArgumentException("pack is not installed: " + pack
                        .packId());
            }

            return reader;
        }

        /** 열어 둔 Reader 모두 닫기 */
        @Override
        public void close() {

            readers
                    .values()
                    .forEach(PackReader::close);
        }
    }

    // 훑기 후보 Pack 파일과 발행 번호(모름이면 null)
    private record Candidate(
            Path file,
            Long publicationSequence
    ) {
    }

    /**
     * 전체 검증을 통과한 Pack 파일의 기록을 Build 디렉터리에 원자 쓰기
     * 정식 출시 버전이 아니면 쓰지 않음, 쓰기 실패는 기록만 남김
     */
    public void writeRecord(
            Path packFile,
            String checksum
    ) {

        String version = releaseVersion();

        if (version == null) {
            return;
        }

        Path buildDirectory = packFile
                .getParent();
        Path temp = null;

        try {
            temp = Files
                    .createTempFile(
                            buildDirectory,
                            "validated-",
                            ".tmp"
                    );
            Files
                    .writeString(
                            temp,
                            JSON_MAPPER
                                    .writeValueAsString(JSON_MAPPER
                                            .createObjectNode()
                                            .put(
                                                    "checksum",
                                                    checksum
                                            )
                                            .put(
                                                    "validatorVersion",
                                                    version
                                            ))
                    );
            Files
                    .move(
                            temp,
                            buildDirectory
                                    .resolve(RECORD_FILE),
                            StandardCopyOption.ATOMIC_MOVE
                    );
        } catch (IOException | JacksonException exception) {
            log
                    .warn(
                            "cannot write validation record for {}: {}",
                            packFile,
                            exception
                                    .getClass()
                                    .getName()
                    );
            deleteQuietly(temp);
        }
    }

    // 정식 출시 버전이면 그 값, 아니면 null
    private String releaseVersion() {

        String version = serverIdentity
                .programVersion();

        return version != null && RELEASE_VERSION
                .matcher(version)
                .matches()
                        ? version
                        : null;
    }

    // 기록의 sha256과 버전이 지금 파일과 서버 버전과 같은지, 없거나 읽지 못하면 false
    private boolean recorded(
            Path packFile,
            String checksum
    ) {

        String version = releaseVersion();
        Path record = packFile
                .resolveSibling(RECORD_FILE);

        if (version == null || !Files
                .isRegularFile(
                        record,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            return false;
        }

        try {
            JsonNode json = JSON_MAPPER
                    .readTree(Files
                            .readString(record));

            return json != null && checksum
                    .equals(text(
                            json,
                            "checksum"
                    ))
                    && version
                            .equals(text(
                                    json,
                                    "validatorVersion"
                            ));
        } catch (IOException | JacksonException exception) {
            return false;
        }
    }

    // 작업 스레드 수, CPU 수와 packId 수와 상한 중 작은 값
    private static int scanThreads(int packCount) {

        return Math
                .max(
                        1,
                        Math
                                .min(
                                        MAX_SCAN_THREADS,
                                        Math
                                                .min(
                                                        packCount,
                                                        Runtime
                                                                .getRuntime()
                                                                .availableProcessors()
                                                )
                                )
                );
    }

    // packId 하나만 따로 훑은 결과
    private Map<InstalledPack, PackReader> scanAlone(
            Path realRoot,
            Path packDirectory
    ) {

        Map<InstalledPack, PackReader> scanned = new LinkedHashMap<>();

        scanPack(
                realRoot,
                packDirectory,
                scanned
        );

        return scanned;
    }

    // 따로 훑은 packId 결과를 found에 합치기, 앞 packId와 buildId가 겹치면 결과를 닫고 found 기준으로 다시 훑어 순차 결과 유지
    private void merge(
            Path realRoot,
            Path packDirectory,
            Map<InstalledPack, PackReader> scanned,
            Map<InstalledPack, PackReader> found
    ) {

        boolean overlaps = scanned
                .keySet()
                .stream()
                .anyMatch(pack -> found
                        .keySet()
                        .stream()
                        .anyMatch(installed -> installed
                                .buildId()
                                .equals(pack
                                        .buildId())));

        if (!overlaps) {
            found
                    .putAll(scanned);
            return;
        }

        scanned
                .values()
                .forEach(PackReader::close);
        scanPack(
                realRoot,
                packDirectory,
                found
        );
    }

    // 끝난 작업의 결과, 실패면 원래 예외 다시 던지기
    private static Map<InstalledPack, PackReader> result(Future<Map<InstalledPack, PackReader>> scan) {

        if (scan
                .state() == Future.State.SUCCESS) {
            return scan
                    .resultNow();
        }

        Throwable failure = scan
                .exceptionNow();

        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }

        if (failure instanceof Error error) {
            throw error;
        }

        throw new IllegalStateException(failure);
    }

    // 예외 없는 파일 삭제
    private static void deleteQuietly(Path file) {

        if (file == null) {
            return;
        }

        try {
            Files
                    .deleteIfExists(file);
        } catch (IOException ignored) {
            // 쓰기 실패 기록이 이미 있어 삭제 실패 무시
        }
    }

    // packId 하나에서 번호가 큰 Build 둘, 하나도 열리지 않으면 모름 Build 중 최근 둘 열기
    private void scanPack(
            Path realRoot,
            Path packDirectory,
            Map<InstalledPack, PackReader> found
    ) {

        List<Candidate> known = new ArrayList<>();
        List<Candidate> unknown = new ArrayList<>();

        for (Path buildDirectory : directories(packDirectory)) {
            Candidate published = published(buildDirectory);

            if (published != null) {
                known
                        .add(published);
                continue;
            }

            for (Path file : entries(buildDirectory)) {
                if (PACK_FILE_NAME
                        .matcher(file
                                .getFileName()
                                .toString())
                        .matches()) {
                    unknown
                            .add(new Candidate(
                                    file,
                                    null
                            ));
                }
            }
        }

        known
                .sort(Comparator
                        .comparing(
                                Candidate::publicationSequence,
                                Comparator
                                        .reverseOrder()
                        )
                        .thenComparing(Candidate::file));
        unknown
                .sort(Comparator
                        .comparing(
                                (Candidate candidate) -> modifiedAt(candidate
                                        .file()),
                                Comparator
                                        .reverseOrder()
                        )
                        .thenComparing(Candidate::file));

        if (openFirst(
                realRoot,
                known,
                found
        ) == 0) {
            openFirst(
                    realRoot,
                    unknown,
                    found
            );
        }
    }

    // 후보를 순서대로 열어 최대 두 Build, 연 개수 반환
    private int openFirst(
            Path realRoot,
            List<Candidate> candidates,
            Map<InstalledPack, PackReader> found
    ) {

        int opened = 0;

        for (Candidate candidate : candidates) {
            if (opened == BUILDS_PER_PACK) {
                break;
            }

            if (open(
                    realRoot,
                    candidate,
                    found
            )) {
                opened++;
            }
        }

        return opened;
    }

    // 이름이 맞는 publication.json의 Pack 파일과 번호, 없거나 맞지 않으면 null
    private static Candidate published(Path buildDirectory) {

        Path publication = buildDirectory
                .resolve(PUBLICATION_FILE);

        if (!Files
                .isRegularFile(
                        publication,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            return null;
        }

        JsonNode json;

        try {
            json = JSON_MAPPER
                    .readTree(Files
                            .readString(publication));
        } catch (IOException | JacksonException exception) {
            skip(
                    publication,
                    "UNREADABLE_PUBLICATION"
            );

            return null;
        }

        JsonNode sequence = json
                .path("publicationSequence");
        String checksum = text(
                json,
                "checksum"
        );
        Matcher hex = CHECKSUM
                .matcher(checksum == null
                        ? ""
                        : checksum);
        boolean matches = sequence
                .isIntegralNumber()
                && sequence
                        .canConvertToLong()
                && sequence
                        .asLong() >= 1
                && buildDirectory
                        .getParent()
                        .getFileName()
                        .toString()
                        .equals(text(
                                json,
                                "packId"
                        ))
                && buildDirectory
                        .getFileName()
                        .toString()
                        .equals(text(
                                json,
                                "buildId"
                        ))
                && hex
                        .matches();

        if (!matches) {
            skip(
                    publication,
                    "PUBLICATION_MISMATCH"
            );

            return null;
        }

        Path file = buildDirectory
                .resolve(hex
                        .group(1) + ".pack");

        if (!Files
                .isRegularFile(
                        file,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            skip(
                    publication,
                    "PUBLICATION_MISMATCH"
            );

            return null;
        }

        return new Candidate(
                file,
                sequence
                        .asLong()
        );
    }

    // Pack 파일 하나 검사 후 found에 추가, 거절이나 읽기 실패 시 이유 기록과 false
    private boolean open(
            Path realRoot,
            Candidate candidate,
            Map<InstalledPack, PackReader> found
    ) {

        Path file = candidate
                .file();
        Matcher name = PACK_FILE_NAME
                .matcher(file
                        .getFileName()
                        .toString());

        if (!name
                .matches()) {
            return false;
        }

        if (!Files
                .isRegularFile(
                        file,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            skip(
                    file,
                    "NOT_A_REGULAR_FILE_IN_CACHE"
            );
            return false;
        }

        String checksum;

        try {
            if (!realPath(file)
                    .startsWith(realRoot)) {
                skip(
                        file,
                        "NOT_A_REGULAR_FILE_IN_CACHE"
                );
                return false;
            }

            checksum = PackFiles
                    .sha256(file);
        } catch (UncheckedIOException | IllegalStateException exception) {
            skip(
                    file,
                    "UNREADABLE"
            );
            return false;
        }

        if (!checksum
                .equals("sha256:" + name
                        .group(1))) {
            skip(
                    file,
                    "CHECKSUM_MISMATCH"
            );
            return false;
        }

        // sha256이 이름과 같고 기록도 같은 sha256이면 무거운 검사 생략
        boolean recorded = recorded(
                file,
                checksum
        );
        PackReader reader;

        try {
            reader = recorded
                    ? PackReader
                            .openValidated(file)
                    : PackReader
                            .open(file);
        } catch (PackValidationException exception) {
            skip(
                    file,
                    exception
                            .reason()
                            .name()
            );
            return false;
        }

        if (!recorded) {
            writeRecord(
                    file,
                    checksum
            );
        }

        PackInfo info = reader
                .info();
        Path buildDirectory = file
                .getParent();

        if (!info
                .buildId()
                .equals(buildDirectory
                        .getFileName()
                        .toString())
                || !info
                        .packId()
                        .equals(buildDirectory
                                .getParent()
                                .getFileName()
                                .toString())) {
            reader
                    .close();

            skip(
                    file,
                    "LOCATION_MISMATCH"
            );
            return false;
        }

        boolean duplicate = found
                .keySet()
                .stream()
                .anyMatch(installed -> installed
                        .buildId()
                        .equals(info
                                .buildId()));

        if (duplicate) {
            reader
                    .close();
            skip(
                    file,
                    "DUPLICATE_BUILD"
            );
            return false;
        }

        found
                .put(
                        new InstalledPack(
                                info
                                        .packId(),
                                info
                                        .buildId(),
                                info
                                        .project(),
                                info
                                        .docVersion(),
                                checksum,
                                candidate
                                        .publicationSequence(),
                                modifiedAt(file),
                                info
                                        .capabilities()
                        ),
                        reader
                );

        return true;
    }

    // 건너뛴 경로와 이유 기록
    private static void skip(
            Path file,
            String reason
    ) {

        log
                .warn(
                        "pack skipped: {} ({})",
                        file,
                        reason
                );
    }

    // 문자열 필드 값, 문자열이 아니면 null
    private static String text(
            JsonNode node,
            String field
    ) {

        JsonNode value = node
                .path(field);

        return value
                .isString()
                ? value
                        .asString()
                : null;
    }

    // 심볼릭 링크가 아닌 하위 디렉터리(이름 순)
    private static List<Path> directories(Path parent) {

        List<Path> directories = new ArrayList<>();

        for (Path entry : entries(parent)) {
            if (Files
                    .isDirectory(
                            entry,
                            LinkOption.NOFOLLOW_LINKS
                    )) {
                directories
                        .add(entry);
            } else if (Files
                    .isSymbolicLink(entry)) {
                skip(
                        entry,
                        "SYMBOLIC_LINK"
                );
            }
        }

        return directories;
    }

    // 디렉터리 항목(이름 순), 읽기 실패 시 빈 목록
    private static List<Path> entries(Path directory) {

        try (Stream<Path> children = Files
                .list(directory)) {
            return children
                    .sorted()
                    .toList();
        } catch (IOException exception) {
            log
                    .warn(
                            "cannot list {}: {}",
                            directory,
                            exception
                                    .getClass()
                                    .getName()
                    );

            return List
                    .of();
        }
    }

    // 링크를 풀어낸 실제 경로
    private static Path realPath(Path path) {

        try {
            return path
                    .toRealPath();
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "cannot resolve " + path,
                    exception
            );
        }
    }

    // 링크를 따르지 않은 파일 수정 시각(초 단위), 읽기 실패 시 EPOCH
    private static Instant modifiedAt(Path file) {

        try {
            return Files
                    .getLastModifiedTime(
                            file,
                            LinkOption.NOFOLLOW_LINKS
                    )
                    .toInstant()
                    .truncatedTo(ChronoUnit.SECONDS);
        } catch (IOException exception) {
            return Instant.EPOCH;
        }
    }
}
