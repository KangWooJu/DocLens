package io.github.kangwooju.doclens.maintenance.testsupport;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * status 파일 모드 실험용 고정 seed fixture, pipeline.builds와 verified_stage_results만 적재
 * SUCCEEDED는 단계 5개와 발행 열, SEALED는 단계 4개와 null 발행 열
 * 기대 보고 파일은 CLI 포매터와 독립인 시험 코드로 만듦
 */
public final class BatchFixture {

    /** 고정 seed */
    public static final long SEED = 20261209L;

    /** 시험 기준 시각, 모든 Build는 이보다 앞섬 */
    public static final Instant AS_OF = Instant
            .parse("2026-12-01T00:00:00Z");

    /** Pack 정확 버전 목록, SyntheticFixture와 같음 */
    public static final List<String> VERSIONS = List
            .of(
                    "4.0.0",
                    "4.0.1",
                    "4.1.0",
                    "4.1.1",
                    "4.1.2"
            );

    private static final String PROJECT = "spring-boot";

    private static final String CONFIG_JSON = "{\"kind\":\"processing-config-v1\"}";

    private static final List<String> STAGES = List
            .of(
                    "PARSE",
                    "CHUNK",
                    "EMBED",
                    "EXPORT",
                    "VERIFY"
            );

    // 적재 batch 크기
    private static final int BATCH = 1_000;

    private final List<Build> builds;

    private final List<Receipt> receipts;

    /** Build 한 행에서 시험이 보는 값 */
    public record Build(
            UUID buildId,
            String exactVersion,
            String status,
            Instant createdAt,
            Long publicationSequence,
            Instant publishedAt,
            int documentCount
    ) {

        /** project-정확 버전 */
        public String packId() {

            return PROJECT + "-" + exactVersion;
        }
    }

    /** verified_stage_results 한 행과 그 Build */
    public record Receipt(
            Build build,
            String stage,
            int itemCount,
            long byteCount,
            Instant createdAt,
            String outputDigest
    ) {
    }

    // 생성한 두 목록
    private BatchFixture(
            List<Build> builds,
            List<Receipt> receipts
    ) {

        this.builds = builds;
        this.receipts = receipts;
    }

    /** SUCCEEDED와 SEALED Build 수로 만든 fixture, 영수증 수는 5 x succeeded + 4 x sealed */
    public static BatchFixture generate(
            int succeeded,
            int sealed
    ) {

        Random random = new Random(SEED);
        List<String> statuses = new ArrayList<>();
        statuses
                .addAll(Collections
                        .nCopies(
                                sealed,
                                "SEALED"
                        ));
        statuses
                .addAll(Collections
                        .nCopies(
                                succeeded,
                                "SUCCEEDED"
                        ));
        Collections
                .shuffle(
                        statuses,
                        random
                );

        int count = statuses
                .size();
        UUID[] ids = new UUID[count];
        String[] versions = new String[count];
        Instant[] created = new Instant[count];
        int[] documents = new int[count];
        Set<UUID> distinct = new HashSet<>();

        for (int index = 0; index < count; index++) {
            ids[index] = new UUID(
                    random
                            .nextLong(),
                    random
                            .nextLong()
            );
            versions[index] = VERSIONS
                    .get(random
                            .nextInt(VERSIONS
                                    .size()));
            created[index] = AS_OF
                    .minusSeconds(2_000L * index + 1_000L + random
                            .nextInt(1_000));
            documents[index] = 1 + random
                    .nextInt(2_000);

            if (!distinct
                    .add(ids[index])) {
                throw new IllegalStateException("duplicate build_id " + ids[index]);
            }
        }

        Map<String, Long> sequences = new HashMap<>();
        Long[] publication = new Long[count];
        Instant[] publishedAt = new Instant[count];

        for (int index = count - 1; index >= 0; index--) {
            if (statuses
                    .get(index)
                    .equals("SUCCEEDED")) {
                publication[index] = sequences
                        .merge(
                                versions[index],
                                1L,
                                Long::sum
                        );
                publishedAt[index] = created[index]
                        .plusSeconds(60L + random
                                .nextInt(540));
            }
        }

        List<Build> builds = new ArrayList<>();
        List<Receipt> receipts = new ArrayList<>();

        for (int index = 0; index < count; index++) {
            Build build = new Build(
                    ids[index],
                    versions[index],
                    statuses
                            .get(index),
                    created[index],
                    publication[index],
                    publishedAt[index],
                    documents[index]
            );
            builds
                    .add(build);
            addReceipts(
                    receipts,
                    build,
                    random
            );
        }

        return new BatchFixture(
                builds,
                receipts
        );
    }

    /** 창 경계 시험용 SEALED Build 세 개를 더한 fixture, created_at은 from, from - 1 us, to */
    public BatchFixture withEdges(
            Instant from,
            Instant to
    ) {

        List<Build> edgeBuilds = new ArrayList<>(builds);
        List<Receipt> edgeReceipts = new ArrayList<>(receipts);
        Random random = new Random(SEED + 1);
        List<Instant> edges = List
                .of(
                        from,
                        from
                                .minusNanos(1_000),
                        to
                );

        for (int index = 0; index < edges
                .size(); index++) {
            Build build = new Build(
                    UUID
                            .nameUUIDFromBytes(("edge:" + index)
                                    .getBytes(StandardCharsets.UTF_8)),
                    VERSIONS
                            .get(0),
                    "SEALED",
                    edges
                            .get(index),
                    null,
                    null,
                    1
            );
            edgeBuilds
                    .add(build);
            addReceipts(
                    edgeReceipts,
                    build,
                    random
            );
        }

        return new BatchFixture(
                List
                        .copyOf(edgeBuilds),
                List
                        .copyOf(edgeReceipts)
        );
    }

    /** Build 목록, 생성 순서 */
    public List<Build> builds() {

        return builds;
    }

    /** 영수증 목록, 생성 순서 */
    public List<Receipt> receipts() {

        return receipts;
    }

    /**
     * superuser 연결에 모든 행 적재, trigger는 session_replication_role로 끔
     * commit 뒤 VACUUM ANALYZE와 CHECKPOINT로 두 arm의 시작 상태를 맞춤
     */
    public void load(Connection connection) throws SQLException {

        connection
                .setAutoCommit(false);

        try (Statement statement = connection
                .createStatement()) {
            statement
                    .execute("SET LOCAL session_replication_role = replica");
        }

        insertBuilds(connection);
        insertReceipts(connection);
        connection
                .commit();
        connection
                .setAutoCommit(true);

        try (Statement statement = connection
                .createStatement()) {
            statement
                    .execute("VACUUM (ANALYZE) pipeline.builds, pipeline.verified_stage_results");
            statement
                    .execute("CHECKPOINT");
        }
    }

    /**
     * [from, to) 창의 기대 보고 파일 바이트
     * 정렬은 build_id 소문자 문자열, 그다음 stage 문자열, UUID.compareTo는 부호 있는 비교라 쓰지 않음
     */
    public byte[] expectedReport(
            Instant from,
            Instant to
    ) {

        StringBuilder report = new StringBuilder();
        receipts
                .stream()
                .filter(receipt -> !receipt
                        .build()
                        .createdAt()
                        .isBefore(from) && receipt
                                .build()
                                .createdAt()
                                .isBefore(to))
                .sorted(Comparator
                        .comparing((Receipt receipt) -> receipt
                                .build()
                                .buildId()
                                .toString())
                        .thenComparing(Receipt::stage))
                .forEach(receipt -> report
                        .append(line(receipt))
                        .append('\n'));

        return report
                .toString()
                .getBytes(StandardCharsets.UTF_8);
    }

    // Build 한 개의 단계 영수증, SEALED는 VERIFY 전까지
    private static void addReceipts(
            List<Receipt> receipts,
            Build build,
            Random random
    ) {

        int stages = build
                .status()
                .equals("SUCCEEDED") ? 5 : 4;

        for (int order = 0; order < stages; order++) {
            receipts
                    .add(new Receipt(
                            build,
                            STAGES
                                    .get(order),
                            1 + random
                                    .nextInt(5_000),
                            1_000L + random
                                    .nextInt(1_000_000),
                            build
                                    .createdAt()
                                    .plusSeconds(10L * (order + 1)),
                            hash(
                                    "digest",
                                    receipts
                                            .size()
                            )
                    ));
        }
    }

    // 명세 열 순서의 TAB 구분 한 줄, 포매터와 따로 구현
    private static String line(Receipt receipt) {

        Build build = receipt
                .build();

        return String
                .join(
                        "\t",
                        build
                                .buildId()
                                .toString(),
                        receipt
                                .stage(),
                        String
                                .valueOf(receipt
                                        .itemCount()),
                        String
                                .valueOf(receipt
                                        .byteCount()),
                        receipt
                                .outputDigest(),
                        stamp(receipt
                                .createdAt()),
                        build
                                .packId(),
                        build
                                .status(),
                        build
                                .publicationSequence() == null ? "-" : String
                                        .valueOf(build
                                                .publicationSequence()),
                        build
                                .publishedAt() == null ? "-" : stamp(build
                                        .publishedAt())
                );
    }

    // 소수 6자리 UTC 시각 문자열
    private static String stamp(Instant instant) {

        OffsetDateTime value = instant
                .atOffset(ZoneOffset.UTC);

        return String
                .format(
                        Locale.ROOT,
                        "%04d-%02d-%02dT%02d:%02d:%02d.%06dZ",
                        value
                                .getYear(),
                        value
                                .getMonthValue(),
                        value
                                .getDayOfMonth(),
                        value
                                .getHour(),
                        value
                                .getMinute(),
                        value
                                .getSecond(),
                        value
                                .getNano() / 1_000
                );
    }

    // pipeline.builds 적재, 해시 열은 행 번호로 정한 값
    private void insertBuilds(Connection connection) throws SQLException {

        String configHash = "sha256:" + sha256(CONFIG_JSON);

        try (PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO pipeline.builds (
                            build_id, job_key, pack_id, source_attribution, created_by, project, exact_version,
                            applicability, run_input_snapshot_hash, input_scope_key, input_snapshot_hash,
                            processing_config_hash, processing_config_json, parser_policy_version,
                            chunker_policy_version, source_digest, document_count, status,
                            pack_object_key, pack_checksum, pack_size_bytes, pack_logical_sha256, created_at,
                            publication_sequence, published_at)
                        VALUES (?, ?, ?, 'synthetic', 'synthetic', ?, ?, 'EXACT_RELEASE', ?, ?, ?, ?, ?, 'p1', 'c1',
                            ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)) {
            for (int index = 0; index < builds
                    .size(); index++) {
                Build build = builds
                        .get(index);
                boolean succeeded = build
                        .status()
                        .equals("SUCCEEDED");
                String id = build
                        .buildId()
                        .toString();
                statement
                        .setObject(
                                1,
                                build
                                        .buildId()
                        );
                statement
                        .setString(
                                2,
                                hash(
                                        "job",
                                        index
                                )
                        );
                statement
                        .setString(
                                3,
                                build
                                        .packId()
                        );
                statement
                        .setString(
                                4,
                                PROJECT
                        );
                statement
                        .setString(
                                5,
                                build
                                        .exactVersion()
                        );
                statement
                        .setString(
                                6,
                                hash(
                                        "run-input",
                                        index
                                )
                        );
                statement
                        .setString(
                                7,
                                hash(
                                        "scope",
                                        index
                                )
                        );
                statement
                        .setString(
                                8,
                                hash(
                                        "snapshot",
                                        index
                                )
                        );
                statement
                        .setString(
                                9,
                                configHash
                        );
                statement
                        .setString(
                                10,
                                CONFIG_JSON
                        );
                statement
                        .setString(
                                11,
                                hash(
                                        "source",
                                        index
                                )
                        );
                statement
                        .setInt(
                                12,
                                build
                                        .documentCount()
                        );
                statement
                        .setString(
                                13,
                                build
                                        .status()
                        );
                statement
                        .setString(
                                14,
                                succeeded ? "packs/" + build
                                        .packId() + "/" + id + "/" + sha256(id) + ".pack" : null
                        );
                statement
                        .setString(
                                15,
                                succeeded ? hash(
                                        "pack",
                                        index
                                ) : null
                        );
                statement
                        .setObject(
                                16,
                                succeeded ? 1_000_000L + index : null
                        );
                statement
                        .setString(
                                17,
                                succeeded ? hash(
                                        "logical",
                                        index
                                ) : null
                        );
                statement
                        .setObject(
                                18,
                                time(build
                                        .createdAt())
                        );
                statement
                        .setObject(
                                19,
                                build
                                        .publicationSequence()
                        );
                statement
                        .setObject(
                                20,
                                time(build
                                        .publishedAt())
                        );
                statement
                        .addBatch();

                if ((index + 1) % BATCH == 0) {
                    statement
                            .executeBatch();
                }
            }

            statement
                    .executeBatch();
        }
    }

    // pipeline.verified_stage_results 적재
    private void insertReceipts(Connection connection) throws SQLException {

        try (PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO pipeline.verified_stage_results (build_id, stage, output_digest, item_count, byte_count, created_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)) {
            for (int index = 0; index < receipts
                    .size(); index++) {
                Receipt receipt = receipts
                        .get(index);
                statement
                        .setObject(
                                1,
                                receipt
                                        .build()
                                        .buildId()
                        );
                statement
                        .setString(
                                2,
                                receipt
                                        .stage()
                        );
                statement
                        .setString(
                                3,
                                receipt
                                        .outputDigest()
                        );
                statement
                        .setInt(
                                4,
                                receipt
                                        .itemCount()
                        );
                statement
                        .setLong(
                                5,
                                receipt
                                        .byteCount()
                        );
                statement
                        .setObject(
                                6,
                                time(receipt
                                        .createdAt())
                        );
                statement
                        .addBatch();

                if ((index + 1) % BATCH == 0) {
                    statement
                            .executeBatch();
                }
            }

            statement
                    .executeBatch();
        }
    }

    // 라벨과 행 번호로 정한 sha256:hex 값
    private static String hash(
            String label,
            int index
    ) {

        return "sha256:" + sha256(label + ":" + index);
    }

    // UTF-8 문자열의 sha256 hex
    private static String sha256(String text) {

        try {
            return HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(text
                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // timestamptz 값, null 유지
    private static OffsetDateTime time(Instant instant) {

        return instant == null ? null : OffsetDateTime
                .ofInstant(
                        instant,
                        ZoneOffset.UTC
                );
    }
}
