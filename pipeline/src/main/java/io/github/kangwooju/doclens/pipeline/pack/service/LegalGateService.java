package io.github.kangwooju.doclens.pipeline.pack.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.PackMetaKey;
import io.github.kangwooju.doclens.pipeline.global.store.ObjectStore;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.IncludeRef;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalCopy;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalEvidence;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalOutcome;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalReport;
import io.github.kangwooju.doclens.pipeline.pack.dto.PackRecord;
import io.github.kangwooju.doclens.pipeline.pack.dto.PublishedPackView;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceRead;
import io.github.kangwooju.doclens.pipeline.pack.helper.LegalNoticeHelper;
import io.github.kangwooju.doclens.pipeline.pack.policy.LegalGatePolicy;
import io.github.kangwooju.doclens.pipeline.pack.policy.ProcessingConfigPolicy;
import io.github.kangwooju.doclens.pipeline.pack.store.LegalCopyStore;
import io.github.kangwooju.doclens.pipeline.pack.store.LocalObjectStore;
import io.github.kangwooju.doclens.pipeline.pack.type.SourceReadOutcome;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 발행 관문 C1, UPLOAD 전 Pack의 출처 기록과 청크 알림 줄을 법적 고정본과 원본 객체(문서와 문서가 푼 include)로 다시 검사
 * 결과는 Build 로그와 Pack 옆 보고 JSON(include 목록 포함), 차단 여부는 호출자가 위반 목록으로 정함
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LegalGateService {

    /** 보고 JSON object key 접미사, Pack object key 뒤에 붙음 */
    public static final String REPORT_SUFFIX = ".legal-report.json";

    // 보고 JSON 형식 이름
    private static final String KIND = "legal-report-v1";

    // 위반 WARN 로그 줄 상한, 나머지는 보고 JSON에만
    private static final int LOGGED_VIOLATIONS = 50;

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private final LegalCopyStore legalCopyStore;
    private final LegalNoticeHelper legalNoticeHelper;
    private final LegalGatePolicy legalGatePolicy;
    private final LocalObjectStore localObjectStore;
    private final ObjectStore objectStore;

    /**
     * 봉인된 Build가 로컬에 게시한 Pack을 검사해 보고 JSON을 게시하고 결과 반환
     * reads는 요청 sources 다음 includes 순서의 원본 읽기 결과
     */
    public LegalReport check(
            BuildRequest request,
            BuildRow build,
            PackRecord pack,
            List<SourceRead> reads
    ) {

        LegalOutcome outcome = evaluate(
                build
                        .project(),
                build
                        .exactVersion(),
                request
                        .sources(),
                request
                        .includes(),
                raws(
                        request,
                        reads
                ),
                read(pack)
        );
        LegalReport report = report(
                pack
                        .objectKey(),
                outcome
                        .violations(),
                outcome
                        .retainedNotices()
        );
        publish(
                report,
                build,
                pack,
                outcome
                        .includes()
        );
        log(
                report,
                build
        );

        return report;
    }

    /**
     * 출처 버전 하나의 문서와 include 원본, Pack 내용으로 C1 판정, 객체 저장소에 쓰지 않음
     * raws는 원본마다 읽은 bytes, 없는 원본은 읽지 못한 원본으로 위반, 발행 스크립트의 읽기 전용 재검사도 사용
     */
    public LegalOutcome evaluate(
            String project,
            String exactVersion,
            List<SourceEntry> sources,
            List<SourceEntry> requestIncludes,
            Map<SourceEntry, byte[]> raws,
            PublishedPackView pack
    ) {

        LegalCopy copy = legalCopyStore
                .copy(
                        project,
                        exactVersion
                )
                .orElse(null);
        List<String> urls = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        Set<String> unpreserved = new LinkedHashSet<>();
        Map<String, List<String>> notices = new TreeMap<>(CanonicalJson::compareCodePoints);
        Map<String, SourceEntry> includes = new TreeMap<>(CanonicalJson::compareCodePoints);
        Set<String> snapshotIds = new LinkedHashSet<>();

        for (SourceEntry source : sources) {
            snapshotIds
                    .add(source
                            .sourceSnapshotId());
            urls
                    .add(source
                            .originalUrl());

            byte[] raw = raws
                    .get(source);

            if (raw == null) {
                unreadable
                        .add(source
                                .originalUrl());
                continue;
            }

            List<byte[]> files = new ArrayList<>();
            files
                    .add(raw);
            notices
                    .put(
                            source
                                    .canonicalUrl(),
                            legalNoticeHelper
                                    .notices(raw)
                    );

            for (IncludeRef include : pack
                    .includes()
                    .getOrDefault(
                            source
                                    .documentId(),
                            List
                                    .of())) {
                SourceEntry entry = includeEntry(
                        requestIncludes,
                        include
                );
                byte[] includeRaw = entry == null ? null : raws
                        .get(entry);

                if (includeRaw == null) {
                    unreadable
                            .add("include " + include
                                    .url());
                    continue;
                }

                if (includes
                        .putIfAbsent(
                                entry
                                        .canonicalUrl(),
                                entry
                        ) == null) {
                    urls
                            .add(entry
                                    .canonicalUrl());
                }

                files
                        .add(includeRaw);
                notices
                        .put(
                                entry
                                        .canonicalUrl(),
                                legalNoticeHelper
                                        .notices(includeRaw)
                        );
            }

            for (String line : legalNoticeHelper
                    .unpreserved(
                            pack
                                    .chunkTexts()
                                    .getOrDefault(
                                            source
                                                    .documentId(),
                                            List
                                                    .of()),
                            files,
                            copy == null ? "" : copy
                                    .copyTermsText()
                    )) {
                unpreserved
                        .add(source
                                .documentId() + " " + line);
            }
        }

        List<String> sortedSnapshotIds = new ArrayList<>(snapshotIds);
        sortedSnapshotIds
                .sort(CanonicalJson::compareCodePoints);
        Map<String, Object> source = legalNoticeHelper
                .source(
                        project,
                        exactVersion,
                        copy,
                        copy == null ? null : LegalGatePolicy.LICENSE_NAMES
                                .get(copy
                                        .license()),
                        notices,
                        sortedSnapshotIds
                );
        Map<String, String> expected = new LinkedHashMap<>();
        Map<String, String> stored = new HashMap<>();
        compareSource(
                project + "-" + exactVersion,
                source,
                pack,
                expected,
                stored
        );
        compareMeta(
                project,
                exactVersion,
                copy,
                sortedSnapshotIds,
                pack,
                expected,
                stored
        );

        List<String> violations = legalGatePolicy
                .violations(new LegalEvidence(
                        project,
                        exactVersion,
                        copy,
                        expected,
                        stored,
                        urls,
                        unreadable,
                        List
                                .copyOf(unpreserved)
                ));

        return new LegalOutcome(
                violations,
                (List<?>) source
                        .get("retainedNotices"),
                List
                        .copyOf(includes
                                .values())
        );
    }

    // 요청 원본마다 읽은 bytes, 읽지 못한 원본은 없음
    private static Map<SourceEntry, byte[]> raws(
            BuildRequest request,
            List<SourceRead> reads
    ) {

        List<SourceEntry> entries = new ArrayList<>(request
                .sources());
        entries
                .addAll(request
                        .includes());
        Map<SourceEntry, byte[]> raws = new HashMap<>();
        int count = entries
                .size();

        for (int index = 0; index < count; index++) {
            SourceRead read = reads
                    .get(index);

            if (read
                    .outcome() == SourceReadOutcome.READ) {
                raws
                        .put(
                                entries
                                        .get(index),
                                read
                                        .document()
                                        .rawBytes()
                        );
            }
        }

        return raws;
    }

    // Pack include와 url, rawSha256이 같은 요청 include, 없으면 null
    private static SourceEntry includeEntry(
            List<SourceEntry> requestIncludes,
            IncludeRef include
    ) {

        for (SourceEntry entry : requestIncludes) {
            if (entry
                    .canonicalUrl()
                    .equals(include
                            .url()) && entry
                                    .rawSha256()
                                    .equals(include
                                            .rawSha256())) {
                return entry;
            }
        }

        return null;
    }

    // sources 항목 필드마다 기대 값과 Pack 메타 값, Pack의 출처 버전 목록, version은 project-exactVersion
    private static void compareSource(
            String version,
            Map<String, Object> source,
            PublishedPackView pack,
            Map<String, String> expected,
            Map<String, String> stored
    ) {

        JsonNode storedSources = metaNode(
                pack,
                PackMetaKey.SOURCES
        );
        JsonNode storedSource = null;
        List<String> storedVersions = new ArrayList<>();

        if (storedSources != null) {
            for (JsonNode entry : storedSources) {
                String entryVersion = entry
                        .path("project")
                        .asString("") + "-" + entry
                                .path("exactVersion")
                                .asString("");
                storedVersions
                        .add(entryVersion);

                if (entryVersion
                        .equals(version)) {
                    storedSource = entry;
                }
            }
        }

        put(
                expected,
                stored,
                "sources.versions",
                List
                        .of(version),
                storedSources == null ? null : CanonicalJson
                        .write(storedVersions)
        );

        List<String> fields = new ArrayList<>(source
                .keySet());
        fields
                .sort(CanonicalJson::compareCodePoints);

        for (String field : fields) {
            put(
                    expected,
                    stored,
                    "sources[" + version + "]." + field,
                    source
                            .get(field),
                    storedSource == null ? null : canonical(storedSource
                            .get(field))
            );
        }
    }

    // licenses, 원본 snapshot 목록, 출처 버전 고정본 요약값, 변경 표시, 비보증 문구의 기대 값과 Pack 메타 값
    private void compareMeta(
            String project,
            String exactVersion,
            LegalCopy copy,
            List<String> snapshotIds,
            PublishedPackView pack,
            Map<String, String> expected,
            Map<String, String> stored
    ) {

        JsonNode embedding = metaNode(
                pack,
                PackMetaKey.EMBEDDING
        );
        boolean vectors = embedding != null && embedding
                .isObject();

        put(
                expected,
                stored,
                PackMetaKey.LICENSES
                        .key(),
                copy == null ? List
                        .of() : List
                                .of(legalNoticeHelper
                                        .license(copy)),
                storedValue(
                        pack,
                        PackMetaKey.LICENSES
                )
        );
        put(
                expected,
                stored,
                PackMetaKey.SOURCE_SNAPSHOT_IDS
                        .key(),
                snapshotIds,
                storedValue(
                        pack,
                        PackMetaKey.SOURCE_SNAPSHOT_IDS
                )
        );
        put(
                expected,
                stored,
                PackMetaKey.LEGAL_DIGEST
                        .key(),
                legalCopyStore
                        .digest(
                                project,
                                exactVersion
                        ),
                storedValue(
                        pack,
                        PackMetaKey.LEGAL_DIGEST
                )
        );
        put(
                expected,
                stored,
                PackMetaKey.MODIFICATIONS
                        .key(),
                vectors ? ProcessingConfigPolicy
                        .modifications(
                                embedding
                                        .path("model")
                                        .asString(""),
                                embedding
                                        .path("revision")
                                        .asString("")
                        ) : ProcessingConfigPolicy
                                .modifications(
                                        null,
                                        null
                                ),
                storedValue(
                        pack,
                        PackMetaKey.MODIFICATIONS
                )
        );
        put(
                expected,
                stored,
                PackMetaKey.DISCLAIMER
                        .key(),
                ProcessingConfigPolicy.DISCLAIMER,
                storedValue(
                        pack,
                        PackMetaKey.DISCLAIMER
                )
        );
    }

    // 키 하나의 기대 canonical JSON과 저장 canonical JSON, 저장 값이 없으면 넣지 않음
    private static void put(
            Map<String, String> expected,
            Map<String, String> stored,
            String key,
            Object expectedValue,
            String storedValue
    ) {

        expected
                .put(
                        key,
                        CanonicalJson
                                .write(expectedValue)
                );

        if (storedValue != null) {
            stored
                    .put(
                            key,
                            storedValue
                    );
        }
    }

    // Pack 메타 키 하나의 canonical JSON, 없으면 null
    private static String storedValue(
            PublishedPackView pack,
            PackMetaKey key
    ) {

        return canonical(metaNode(
                pack,
                key
        ));
    }

    // Pack 메타 키 하나의 JSON 트리, 없으면 null
    private static JsonNode metaNode(
            PublishedPackView pack,
            PackMetaKey key
    ) {

        String value = pack
                .meta()
                .get(key
                        .key());

        return value == null ? null : json(value);
    }

    // JSON 값의 canonical JSON, 없으면 null
    private static String canonical(JsonNode node) {

        return node == null ? null : CanonicalJson
                .canonicalize(node
                        .toString());
    }

    /** Pack object key 옆 보고 JSON key, 위반과 retainedNotices 묶음 수, 경로 수, 바이트 수 */
    public static LegalReport report(
            String packObjectKey,
            List<String> violations,
            List<?> retained
    ) {

        int paths = 0;

        for (Object group : retained) {
            paths += ((List<?>) ((Map<?, ?>) group)
                    .get("paths"))
                    .size();
        }

        return new LegalReport(
                packObjectKey + REPORT_SUFFIX,
                violations,
                retained
                        .size(),
                paths,
                CanonicalJson
                        .write(retained)
                        .getBytes(StandardCharsets.UTF_8).length
        );
    }

    // 보고 JSON을 Pack 옆에 한 번만 게시, 같은 bytes면 채택
    private void publish(
            LegalReport report,
            BuildRow build,
            PackRecord pack,
            List<SourceEntry> includes
    ) {

        List<Object> includeList = new ArrayList<>();

        for (SourceEntry include : includes) {
            includeList
                    .add(Map
                            .of(
                                    "url",
                                    include
                                            .canonicalUrl(),
                                    "rawSha256",
                                    include
                                            .rawSha256(),
                                    "rawObjectKey",
                                    include
                                            .rawObjectKey()
                            ));
        }

        Map<String, Object> json = new HashMap<>();
        json
                .put(
                        "kind",
                        KIND
                );
        json
                .put(
                        "mode",
                        LegalGatePolicy.MODE
                );
        json
                .put(
                        "buildId",
                        build
                                .buildId()
                                .toString()
                );
        json
                .put(
                        "project",
                        build
                                .project()
                );
        json
                .put(
                        "exactVersion",
                        build
                                .exactVersion()
                );
        json
                .put(
                        "packObjectKey",
                        pack
                                .objectKey()
                );
        json
                .put(
                        "packChecksum",
                        pack
                                .checksum()
                );
        json
                .put(
                        "violations",
                        report
                                .violations()
                );
        json
                .put(
                        "includes",
                        includeList
                );
        json
                .put(
                        "retainedNotices",
                        Map
                                .of(
                                        "groups",
                                        report
                                                .retainedNoticeGroups(),
                                        "paths",
                                        report
                                                .retainedNoticePaths(),
                                        "bytes",
                                        report
                                                .retainedNoticesBytes()
                                )
                );

        String text = CanonicalJson
                .write(json);

        try {
            Path file = Files
                    .createTempFile(
                            "legal-report-",
                            ".json"
                    );

            try {
                Files
                        .writeString(
                                file,
                                text
                        );
                objectStore
                        .publish(
                                report
                                        .objectKey(),
                                file,
                                CanonicalJson
                                        .sha256(text)
                        );
            } finally {
                Files
                        .deleteIfExists(file);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    // 위반마다 WARN 한 줄(상한까지)과 요약 INFO 한 줄
    private static void log(
            LegalReport report,
            BuildRow build
    ) {

        List<String> violations = report
                .violations();
        int logged = Math
                .min(
                        violations
                                .size(),
                        LOGGED_VIOLATIONS
                );

        for (int index = 0; index < logged; index++) {
            log
                    .warn(
                            "legalGate buildId={} violation={}",
                            build
                                    .buildId(),
                            violations
                                    .get(index)
                    );
        }

        log
                .info(
                        "legalGate buildId={} mode={} violations={} retainedNoticeGroups={} retainedNoticePaths={} retainedNoticesBytes={} report={}",
                        build
                                .buildId(),
                        LegalGatePolicy.MODE,
                        violations
                                .size(),
                        report
                                .retainedNoticeGroups(),
                        report
                                .retainedNoticePaths(),
                        report
                                .retainedNoticesBytes(),
                        report
                                .objectKey()
                );
    }

    // 게시한 Pack의 메타, 문서별 include, 문서별 청크와 탭 변형 글, 로컬 Pack이 없으면 객체 저장소에서 받음
    private PublishedPackView read(PackRecord pack) {

        String objectKey = pack
                .objectKey();
        Path local = localObjectStore
                .resolve(objectKey);

        if (Files
                .isRegularFile(local)) {
            return read(local);
        }

        byte[] bytes = objectStore
                .read(objectKey)
                .orElseThrow(() -> new IllegalStateException("published pack is missing: " + objectKey));

        try {
            Path file = Files
                    .createTempFile(
                            "legal-gate-",
                            ".pack"
                    );

            try {
                Files
                        .write(
                                file,
                                bytes
                        );

                return read(file);
            } finally {
                Files
                        .deleteIfExists(file);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** Pack 파일 하나의 메타, 문서 원본, include, 청크 글 */
    public static PublishedPackView read(Path file) {

        try (PackReader reader = PackReader
                .open(file)) {
            return reader
                    .query(connection -> {
                        try (Statement statement = connection
                                .createStatement()) {
                            return new PublishedPackView(
                                    meta(statement),
                                    sources(statement),
                                    includes(statement),
                                    chunkTexts(statement)
                            );
                        }
                    });
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // pack_meta 키별 JSON 텍스트
    private static Map<String, String> meta(Statement statement) throws SQLException {

        Map<String, String> meta = new HashMap<>();

        try (ResultSet rows = statement
                .executeQuery("SELECT key, value FROM pack_meta")) {
            while (rows
                    .next()) {
                meta
                        .put(
                                rows
                                        .getString(1),
                                rows
                                        .getString(2)
                        );
            }
        }

        return meta;
    }

    // Pack 문서마다 원본 항목, documentId 순, 원본 object key는 Pack에 없어 빈 문자열
    private static List<SourceEntry> sources(Statement statement) throws SQLException {

        List<SourceEntry> sources = new ArrayList<>();

        try (ResultSet rows = statement
                .executeQuery("SELECT document_id, document_type, url, source_snapshot_id, raw_sha256, source_map_json FROM documents ORDER BY document_id")) {
            while (rows
                    .next()) {
                JsonNode sourceMap = json(rows
                        .getString(6));
                sources
                        .add(new SourceEntry(
                                rows
                                        .getString(1),
                                DocumentType
                                        .fromWireValue(rows
                                                .getString(2)),
                                rows
                                        .getString(3),
                                sourceMap
                                        .path("originalUrl")
                                        .asString(""),
                                sourceMap
                                        .path("finalUrl")
                                        .asString(""),
                                rows
                                        .getString(4),
                                rows
                                        .getString(5),
                                ""
                        ));
            }
        }

        return sources;
    }

    // 문서별 source_map_json includes의 url과 rawSha256
    private static Map<String, List<IncludeRef>> includes(Statement statement) throws SQLException {

        Map<String, List<IncludeRef>> includes = new HashMap<>();

        try (ResultSet rows = statement
                .executeQuery("SELECT document_id, source_map_json FROM documents")) {
            while (rows
                    .next()) {
                List<IncludeRef> list = new ArrayList<>();

                for (JsonNode include : json(rows
                        .getString(2))
                        .path("includes")) {
                    list
                            .add(new IncludeRef(
                                    include
                                            .path("url")
                                            .asString(""),
                                    include
                                            .path("rawSha256")
                                            .asString("")
                            ));
                }

                includes
                        .put(
                                rows
                                        .getString(1),
                                list
                        );
            }
        }

        return includes;
    }

    // 문서별 청크 본문과 탭 변형 코드
    private static Map<String, List<String>> chunkTexts(Statement statement) throws SQLException {

        Map<String, List<String>> texts = new HashMap<>();

        try (ResultSet rows = statement
                .executeQuery("""
                        SELECT document_id, content FROM chunks
                        UNION ALL
                        SELECT c.document_id, v.code FROM code_variants v JOIN chunks c ON c.rowid = v.chunk_rowid
                        """)) {
            while (rows
                    .next()) {
                texts
                        .computeIfAbsent(
                                rows
                                        .getString(1),
                                documentId -> new ArrayList<>()
                        )
                        .add(rows
                                .getString(2));
            }
        }

        return texts;
    }

    // JSON 텍스트의 트리
    private static JsonNode json(String text) {

        try {
            return JSON
                    .readTree(text);
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "pack JSON is invalid",
                    exception
            );
        }
    }
}
