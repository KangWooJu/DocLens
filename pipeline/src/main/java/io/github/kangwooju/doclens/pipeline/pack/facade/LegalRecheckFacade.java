package io.github.kangwooju.doclens.pipeline.pack.facade;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalOutcome;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalReport;
import io.github.kangwooju.doclens.pipeline.pack.dto.PublishedPackView;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.helper.LegalNoticeHelper;
import io.github.kangwooju.doclens.pipeline.pack.policy.LegalGatePolicy;
import io.github.kangwooju.doclens.pipeline.pack.service.LegalGateService;
import io.github.kangwooju.doclens.pipeline.pack.store.LegalCopyStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 발행 스크립트의 발행 관문 C1 읽기 전용 재검사, Spring 없이 Pack 파일, 보고 JSON, 내려받은 원본 디렉터리로 다시 판정
 * 문서 원본은 Pack documents 표, include 원본은 보고 JSON include 목록, 원본 파일 이름은 원본 sha256 hex
 * 파일이 없거나 bytes의 sha256이 다르면 읽지 못한 원본으로 위반, 객체 저장소에는 아무것도 쓰지 않음
 */
public class LegalRecheckFacade {

    // 재검사 결과 JSON 형식 이름
    private static final String KIND = "legal-recheck-v1";

    // 원본 sha256 값 접두어
    private static final String SHA256_PREFIX = "sha256:";

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private final LegalGateService legalGateService;

    /** classpath 고정본으로 판정하는 Service, 객체 저장소가 없어 보고 JSON 게시는 하지 않음 */
    public LegalRecheckFacade() {

        this.legalGateService = new LegalGateService(
                new LegalCopyStore(),
                new LegalNoticeHelper(),
                new LegalGatePolicy(),
                null,
                null
        );
    }

    /** Pack과 그 보고 JSON, 원본 디렉터리로 다시 판정하고 결과 JSON을 out에 쓴 뒤 결과 반환 */
    public LegalReport recheck(
            Path packFile,
            Path reportFile,
            Path rawDirectory,
            Path out
    ) throws IOException {

        JsonNode stored = JSON
                .readTree(Files
                        .readString(reportFile));
        String checksum = SHA256_PREFIX + sha256Hex(Files
                .readAllBytes(packFile));

        if (!checksum
                .equals(stored
                        .path("packChecksum")
                        .asString(""))) {
            throw new IllegalArgumentException("legal report belongs to another pack: " + stored
                    .path("packChecksum")
                    .asString(""));
        }

        PublishedPackView pack = LegalGateService
                .read(packFile);
        List<SourceEntry> includes = includes(stored);
        Map<SourceEntry, byte[]> raws = new HashMap<>();
        List<SourceEntry> entries = new ArrayList<>(pack
                .sources());
        entries
                .addAll(includes);

        for (SourceEntry entry : entries) {
            byte[] raw = raw(
                    rawDirectory,
                    entry
                            .rawSha256()
            );

            if (raw != null) {
                raws
                        .put(
                                entry,
                                raw
                        );
            }
        }

        LegalOutcome outcome = legalGateService
                .evaluate(
                        stored
                                .path("project")
                                .asString(""),
                        stored
                                .path("exactVersion")
                                .asString(""),
                        pack
                                .sources(),
                        includes,
                        raws,
                        pack
                );
        LegalReport report = LegalGateService
                .report(
                        stored
                                .path("packObjectKey")
                                .asString(""),
                        outcome
                                .violations(),
                        outcome
                                .retainedNotices()
                );
        write(
                out,
                stored,
                checksum,
                report
        );

        return report;
    }

    // 보고 JSON include 목록의 원본 항목, 문서 id와 snapshot은 보고에 없어 빈 문자열
    private static List<SourceEntry> includes(JsonNode stored) {

        List<SourceEntry> includes = new ArrayList<>();

        for (JsonNode include : stored
                .path("includes")) {
            String url = include
                    .path("url")
                    .asString("");
            includes
                    .add(new SourceEntry(
                            "",
                            DocumentType.EXAMPLE,
                            url,
                            url,
                            url,
                            "",
                            include
                                    .path("rawSha256")
                                    .asString(""),
                            include
                                    .path("rawObjectKey")
                                    .asString("")
                    ));
        }

        return includes;
    }

    // sha256 hex 이름의 원본 bytes, 없거나 내용 hash가 다르면 null
    private static byte[] raw(
            Path rawDirectory,
            String rawSha256
    ) throws IOException {

        String hex = rawSha256
                .startsWith(SHA256_PREFIX) ? rawSha256
                        .substring(SHA256_PREFIX
                                .length()) : rawSha256;

        if (!hex
                .matches("[0-9a-f]{64}")) {
            return null;
        }

        Path file = rawDirectory
                .resolve(hex);

        if (!Files
                .isRegularFile(file)) {
            return null;
        }

        byte[] bytes = Files
                .readAllBytes(file);

        return hex
                .equals(sha256Hex(bytes)) ? bytes : null;
    }

    // 결과 JSON, 형식, Build, Pack checksum, 위반, retainedNotices 크기, 보고 JSON에 저장된 위반 수
    private static void write(
            Path out,
            JsonNode stored,
            String checksum,
            LegalReport report
    ) throws IOException {

        Map<String, Object> json = new LinkedHashMap<>();
        json
                .put(
                        "kind",
                        KIND
                );
        json
                .put(
                        "buildId",
                        stored
                                .path("buildId")
                                .asString("")
                );
        json
                .put(
                        "packChecksum",
                        checksum
                );
        json
                .put(
                        "violations",
                        report
                                .violations()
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
        Files
                .writeString(
                        out,
                        CanonicalJson
                                .write(json)
                );
    }

    // bytes의 SHA-256 hex
    private static String sha256Hex(byte[] bytes) {

        try {
            return HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
