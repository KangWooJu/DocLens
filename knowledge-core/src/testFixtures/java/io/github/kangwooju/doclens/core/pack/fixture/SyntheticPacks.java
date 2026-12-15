package io.github.kangwooju.doclens.core.pack.fixture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.core.pack.dto.PackMeta;
import io.github.kangwooju.doclens.core.pack.dto.PackSection;
import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.fixture.PackRestorer.RestoredPack;

/**
 * 부하 시험용 합성 Pack 생성기
 * 원본 Pack을 복원해 k번 복제한 Pack을 `<out>/packs/<packId>/<buildId>/<sha256>.pack` 캐시 배치로 쓰기
 * out은 mcp-server의 DOCLENS_CACHE 루트, 복제 0은 원본 id, 복제 n은 `TestPacks.id(원본 id + ":" + n)`
 */
public final class SyntheticPacks {

    /** 쓴 Build 전체 목록 파일 이름(쉼표 구분 한 줄) */
    public static final String BUILDS_FILE = "expect-builds.txt";

    /** 첫 packId의 답하는 Build 파일 이름 */
    public static final String ANSWERING_BUILD_FILE = "expect-build.txt";

    private static final String VERIFY = "--verify";

    private static final Set<String> OPTIONS = Set
            .of(
                    "--source",
                    "--out",
                    "--axis",
                    "--copies",
                    "--project",
                    "--versions",
                    "--builds",
                    VERIFY
            );

    private static final long BUILD_MTIME_STEP_SECONDS = 60;

    // 정적 메서드 전용
    private SyntheticPacks() {
    }

    /** 명령행 실행, 인자가 틀리면 IllegalArgumentException */
    public static void main(String[] args) {

        run(args);
    }

    /** 인자대로 검증 또는 생성, 쓴 Build 목록 반환(검증은 빈 목록) */
    public static List<Build> run(String[] args) {

        Map<String, String> options = options(args);
        Path source = Path
                .of(required(
                        options,
                        "--source"
                ));

        if (!Files
                .isRegularFile(source)) {
            throw new IllegalArgumentException("--source is not a file: " + source);
        }

        if (options
                .containsKey(VERIFY)) {
            if (options
                    .size() != 2) {
                throw new IllegalArgumentException(VERIFY + " takes only --source");
            }

            verify(source);

            return List
                    .of();
        }

        return generate(
                source,
                options
        );
    }

    // 원본 왕복 쓰기를 임시 디렉터리에 하고 표별 행 sha256 비교, 결과 파일은 지움
    private static void verify(Path source) {

        RestoredPack pack = PackRestorer
                .restore(source);
        Path directory;

        try {
            directory = Files
                    .createTempDirectory("p9-verify");
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }

        try {
            PackWriteResult rewritten = PackRestorer
                    .write(
                            pack,
                            directory
                                    .resolve("roundtrip.pack")
                    );
            Map<String, String> expected = PackRestorer
                    .tableSha256(source);
            Map<String, String> actual = PackRestorer
                    .tableSha256(rewritten
                            .path());

            if (!expected
                    .equals(actual)) {
                throw new IllegalStateException(
                        "round trip differs, source " + expected + ", rewritten " + actual
                );
            }

            System.out
                    .println("verify ok: " + expected
                            .size() + " tables match, " + chunkCount(pack
                                    .documents()) + " chunks");
        } finally {
            deleteTree(directory);
        }
    }

    // 축별 packId마다 Build를 쓰고 목록 파일과 요약 출력
    private static List<Build> generate(
            Path source,
            Map<String, String> options
    ) {

        Path out = Path
                .of(required(
                        options,
                        "--out"
                ));
        String axis = required(
                options,
                "--axis"
        );
        int copies = positive(
                options,
                "--copies",
                null
        );
        int builds = positive(
                options,
                "--builds",
                "2"
        );
        boolean countAxis = switch (axis) {
            case "size" -> false;
            case "count" -> true;
            default -> throw new IllegalArgumentException("--axis must be size or count: " + axis);
        };

        if (!countAxis
                && (options
                        .containsKey("--project")
                        || options
                                .containsKey("--versions"))) {
            throw new IllegalArgumentException("--project and --versions are for --axis count only");
        }

        RestoredPack pack = PackRestorer
                .restore(source);

        if (!pack
                .omissions()
                .isEmpty()) {
            throw new IllegalStateException(
                    "source has " + pack
                            .omissions()
                            .size() + " vector_omissions rows, synthetic Packs need 0"
            );
        }

        String project = countAxis
                ? required(
                        options,
                        "--project"
                )
                : pack
                        .meta()
                        .project();
        List<String> versions = countAxis
                ? versions(required(
                        options,
                        "--versions"
                ))
                : List
                        .of(pack
                                .meta()
                                .docVersion());
        Instant now = Instant
                .now()
                .truncatedTo(ChronoUnit.SECONDS);
        List<Build> written = new ArrayList<>();

        for (String version : versions) {
            String packId = countAxis
                    ? project + "-" + version
                    : pack
                            .meta()
                            .packId();
            Path packDirectory = out
                    .resolve("packs")
                    .resolve(packId);

            if (Files
                    .exists(packDirectory)) {
                throw new IllegalArgumentException("pack directory already exists: " + packDirectory);
            }

            RestoredPack copied = copies(
                    pack,
                    copies,
                    version
            );

            for (int build = 1; build <= builds; build++) {
                written
                        .add(write(
                                copied,
                                meta(
                                        pack
                                                .meta(),
                                        packId,
                                        project,
                                        version,
                                        buildId(
                                                packId,
                                                build
                                        )
                                ),
                                packDirectory,
                                now
                                        .minusSeconds(BUILD_MTIME_STEP_SECONDS * (build - 1))
                        ));
            }
        }

        writeLists(
                out,
                written
        );
        written
                .forEach(build -> System.out
                        .println(build));

        return written;
    }

    // Build 하나를 buildId 디렉터리에 쓰고 내용 sha256 이름으로 옮긴 뒤 수정 시각 지정
    private static Build write(
            RestoredPack copied,
            PackMeta meta,
            Path packDirectory,
            Instant modifiedAt
    ) {

        Path buildDirectory = packDirectory
                .resolve(meta
                        .buildId());

        try {
            Files
                    .createDirectories(buildDirectory);

            PackWriteResult result = PackRestorer
                    .write(
                            new RestoredPack(
                                    meta,
                                    copied
                                            .embedding(),
                                    copied
                                            .truncatedChunks(),
                                    copied
                                            .documents(),
                                    copied
                                            .vectors(),
                                    copied
                                            .omissions()
                            ),
                            buildDirectory
                                    .resolve("writing.pack")
                    );
            Path file = Files
                    .move(
                            result
                                    .path(),
                            buildDirectory
                                    .resolve(result
                                            .checksum()
                                            .substring("sha256:"
                                                    .length()) + ".pack")
                    );

            Files
                    .setLastModifiedTime(
                            file,
                            FileTime
                                    .from(modifiedAt)
                    );

            return new Build(
                    meta
                            .packId(),
                    meta
                            .buildId(),
                    file,
                    result
                            .checksum(),
                    result
                            .logicalContentSha256(),
                    chunkCount(copied
                            .documents()),
                    result
                            .sizeBytes()
            );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    // 원본 문서와 벡터의 k 복제, exactVersion은 version으로 다시 쓰고 잘린 청크 수도 k배
    private static RestoredPack copies(
            RestoredPack pack,
            int copies,
            String version
    ) {

        List<PackDocument> documents = new ArrayList<>();
        Map<String, float[]> vectors = new HashMap<>();

        for (int copy = 0; copy < copies; copy++) {
            for (PackDocument document : pack
                    .documents()) {
                PackDocument copied = copy(
                        document,
                        copy,
                        version
                );

                documents
                        .add(copied);

                List<PackChunk> sourceChunks = chunks(document);
                List<PackChunk> copiedChunks = chunks(copied);

                for (int index = 0; index < sourceChunks
                        .size(); index++) {
                    vectors
                            .put(
                                    copiedChunks
                                            .get(index)
                                            .chunkId(),
                                    pack
                                            .vectors()
                                            .get(sourceChunks
                                                    .get(index)
                                                    .chunkId())
                            );
                }
            }
        }

        return new RestoredPack(
                pack
                        .meta(),
                pack
                        .embedding(),
                pack
                        .truncatedChunks() * copies,
                documents,
                vectors,
                Map
                        .of()
        );
    }

    // 문서 하나의 복제 n, documentId, sectionId, parentSectionId, chunkId만 바꿈
    private static PackDocument copy(
            PackDocument document,
            int copy,
            String version
    ) {

        return new PackDocument(
                copyId(
                        document
                                .documentId(),
                        copy
                ),
                document
                        .url(),
                document
                        .title(),
                document
                        .documentType(),
                version,
                document
                        .sourceSnapshotId(),
                document
                        .rawSha256(),
                document
                        .sourceMapJson(),
                document
                        .sections()
                        .stream()
                        .map(section -> new PackSection(
                                copyId(
                                        section
                                                .sectionId(),
                                        copy
                                ),
                                section
                                        .parentSectionId() == null
                                        ? null
                                        : copyId(
                                                section
                                                        .parentSectionId(),
                                                copy
                                        ),
                                section
                                        .anchor(),
                                section
                                        .headingPath(),
                                section
                                        .ordinal(),
                                section
                                        .chunks()
                                        .stream()
                                        .map(chunk -> new PackChunk(
                                                copyId(
                                                        chunk
                                                                .chunkId(),
                                                        copy
                                                ),
                                                chunk
                                                        .ordinal(),
                                                chunk
                                                        .content(),
                                                chunk
                                                        .headingPath(),
                                                chunk
                                                        .blocksJson(),
                                                chunk
                                                        .sourceMapJson(),
                                                chunk
                                                        .codeVariants(),
                                                chunk
                                                        .identifiers(),
                                                chunk
                                                        .docLinks()
                                        ))
                                        .toList()
                        ))
                        .toList()
        );
    }

    // 복제 0은 원본 id, 그 밖은 `TestPacks.id(원본 id + ":" + n)`
    private static String copyId(
            String id,
            int copy
    ) {

        return copy == 0
                ? id
                : TestPacks
                        .id(id + ":" + copy);
    }

    // 원본 메타에서 packId, project, docVersion, buildId만 바꾼 메타
    private static PackMeta meta(
            PackMeta source,
            String packId,
            String project,
            String version,
            String buildId
    ) {

        return new PackMeta(
                packId,
                project,
                version,
                buildId,
                source
                        .inputSnapshotHash(),
                source
                        .processingConfigHash(),
                source
                        .parserPolicyVersion(),
                source
                        .chunkerPolicyVersion(),
                source
                        .sourceAttribution(),
                source
                        .sourceSnapshotIds(),
                source
                        .createdBy(),
                source
                        .legal()
        );
    }

    /** `sha256("p9:" + packId + ":" + b)` 앞 32 hex의 8-4-4-4-12 모양 buildId */
    public static String buildId(
            String packId,
            int build
    ) {

        String hex = TestPacks
                .id("p9:" + packId + ":" + build)
                .substring("sha256:"
                        .length());

        return String
                .join(
                        "-",
                        hex
                                .substring(
                                        0,
                                        8
                                ),
                        hex
                                .substring(
                                        8,
                                        12
                                ),
                        hex
                                .substring(
                                        12,
                                        16
                                ),
                        hex
                                .substring(
                                        16,
                                        20
                                ),
                        hex
                                .substring(
                                        20,
                                        32
                                )
                );
    }

    // out에 전체 buildId 쉼표 목록과 첫 packId의 b=1 buildId 파일 쓰기
    private static void writeLists(
            Path out,
            List<Build> written
    ) {

        try {
            Files
                    .writeString(
                            out
                                    .resolve(BUILDS_FILE),
                            String
                                    .join(
                                            ",",
                                            written
                                                    .stream()
                                                    .map(Build::buildId)
                                                    .toList()
                                    ) + "\n",
                            StandardCharsets.UTF_8
                    );
            Files
                    .writeString(
                            out
                                    .resolve(ANSWERING_BUILD_FILE),
                            written
                                    .getFirst()
                                    .buildId() + "\n",
                            StandardCharsets.UTF_8
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    // 이름과 값 쌍 인자 해석, 모르는 이름과 중복, 값 빠짐 거절
    private static Map<String, String> options(String[] args) {

        Map<String, String> options = new LinkedHashMap<>();

        for (int index = 0; index < args.length; index++) {
            String name = args[index];

            if (!OPTIONS
                    .contains(name)) {
                throw new IllegalArgumentException("unknown argument " + name + ", expected " + OPTIONS);
            }

            String value = VERIFY
                    .equals(name)
                    ? ""
                    : index + 1 < args.length
                            ? args[++index]
                            : null;

            if (value == null) {
                throw new IllegalArgumentException(name + " needs a value");
            }

            if (options
                    .put(
                            name,
                            value
                    ) != null) {
                throw new IllegalArgumentException(name + " is given twice");
            }
        }

        return options;
    }

    // 필수 인자 값, 없거나 비면 거절
    private static String required(
            Map<String, String> options,
            String name
    ) {

        String value = options
                .get(name);

        if (value == null
                || value
                        .isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }

        return value;
    }

    // 양의 정수 인자, 없으면 기본값(기본값도 없으면 필수)
    private static int positive(
            Map<String, String> options,
            String name,
            String fallback
    ) {

        String value = fallback == null
                ? required(
                        options,
                        name
                )
                : options
                        .getOrDefault(
                                name,
                                fallback
                        );
        int number;

        try {
            number = Integer
                    .parseInt(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " must be an integer: " + value);
        }

        if (number < 1) {
            throw new IllegalArgumentException(name + " must be at least 1: " + value);
        }

        return number;
    }

    // 쉼표 구분 버전 목록, 빈 칸과 중복 거절
    private static List<String> versions(String value) {

        List<String> versions = Stream
                .of(value
                        .split(
                                ",",
                                -1
                        ))
                .map(String::strip)
                .toList();

        if (versions
                .stream()
                .anyMatch(String::isEmpty)
                || Set
                        .copyOf(versions)
                        .size() != versions
                                .size()) {
            throw new IllegalArgumentException("--versions must be distinct non-empty versions: " + value);
        }

        return versions;
    }

    // 문서의 모든 청크(섹션 ordinal, 청크 ordinal 순)
    private static List<PackChunk> chunks(PackDocument document) {

        return document
                .sections()
                .stream()
                .flatMap(section -> section
                        .chunks()
                        .stream())
                .toList();
    }

    // 문서 목록의 청크 수
    private static long chunkCount(List<PackDocument> documents) {

        return documents
                .stream()
                .mapToLong(document -> chunks(document)
                        .size())
                .sum();
    }

    // 디렉터리와 그 안 파일 모두 삭제
    private static void deleteTree(Path directory) {

        try (Stream<Path> paths = Files
                .walk(directory)) {
            for (Path path : paths
                    .sorted(Comparator
                            .reverseOrder())
                    .toList()) {
                Files
                        .delete(path);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 쓴 Build 하나, checksum은 파일 전체 `sha256:` hash */
    public record Build(
            String packId,
            String buildId,
            Path file,
            String checksum,
            String logicalContentSha256,
            long chunks,
            long sizeBytes
    ) {
    }
}
