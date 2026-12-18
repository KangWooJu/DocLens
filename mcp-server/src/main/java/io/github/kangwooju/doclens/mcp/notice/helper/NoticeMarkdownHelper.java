package io.github.kangwooju.doclens.mcp.notice.helper;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.pack.type.PackMetaKey;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * Pack 출처 기록의 Markdown 변환
 * 앞 세 절은 Pack Release NOTICE 생성 규칙과 같은 순서, 원문 문구는 바꾸지 않고 코드 블록에 그대로
 * 출처 기록 키가 없거나 읽을 수 없는 값은 빈 값으로 보고 안내 문장으로 대신함
 */
@Component
public class NoticeMarkdownHelper {

    private static final JsonMapper JSON_MAPPER = JsonMapper
            .builder()
            .build();

    private static final Pattern BACKTICKS = Pattern
            .compile("`+");

    private static final int MIN_FENCE = 3;

    /** 설치 Pack 하나와 pack_meta 원문으로 만든 Markdown */
    public String render(
            InstalledPack pack,
            Map<String, String> meta
    ) {

        JsonNode sources = json(
                meta,
                PackMetaKey.SOURCES
        );
        StringBuilder out = new StringBuilder();

        out
                .append("# Notices for ")
                .append(pack
                        .project())
                .append(' ')
                .append(pack
                        .exactVersion())
                .append("\n\nPack `")
                .append(pack
                        .packId())
                .append("`, build `")
                .append(pack
                        .buildId())
                .append("`.\n");

        if (!meta
                .containsKey(PackMetaKey.SOURCES
                        .key())) {
            out
                    .append("\nThis Pack was built before DocLens recorded source licenses and notices in the Pack. ")
                    .append("Install a newer Pack to see them.\n\nSource attribution: ")
                    .append(text(json(
                            meta,
                            PackMetaKey.SOURCE_ATTRIBUTION
                    )))
                    .append('\n');

            return out
                    .toString();
        }

        out
                .append("\n## NOTICE\n");

        for (JsonNode source : sources) {
            out
                    .append("\n### ")
                    .append(label(source))
                    .append("\n\n");
            block(
                    out,
                    text(source
                            .path("noticeTemplate")
                            .path("rendered")),
                    "No NOTICE is recorded for this source version."
            );

            String terms = text(source
                    .path("documentCopyTerms")
                    .path("text"));

            // 문서 자체의 복제 조건 문단, 고정된 출처만, Release NOTICE와 같은 자리
            if (!terms
                    .isEmpty()) {
                out
                        .append("\nDocumentation copy terms (`")
                        .append(text(source
                                .path("documentCopyTerms")
                                .path("path")))
                        .append("`):\n\n");
                block(
                        out,
                        terms,
                        ""
                );
            }
        }

        out
                .append("\n## Modifications\n\n")
                .append(orNone(text(json(
                        meta,
                        PackMetaKey.MODIFICATIONS
                ))))
                .append("\n\n## Disclaimer\n\n")
                .append(orNone(text(json(
                        meta,
                        PackMetaKey.DISCLAIMER
                ))))
                .append("\n\n## Sources\n");

        for (JsonNode source : sources) {
            source(
                    out,
                    source
            );
        }

        out
                .append("\n## Licenses\n");

        for (JsonNode license : json(
                meta,
                PackMetaKey.LICENSES
        )) {
            out
                    .append("\n### ")
                    .append(orNone(text(license
                            .path("spdx"))))
                    .append("\n\nsha256 `")
                    .append(text(license
                            .path("sha256")))
                    .append("`\n\n");
            block(
                    out,
                    text(license
                            .path("text")),
                    "No license text is recorded."
            );
        }

        out
                .append("\n## Legal digest\n\n`")
                .append(text(json(
                        meta,
                        PackMetaKey.LEGAL_DIGEST
                )))
                .append("`\n");

        return out
                .toString();
    }

    // 출처 버전 하나의 저장소, 고정 커밋, 라이선스, 원본 알림 요약
    private static void source(
            StringBuilder out,
            JsonNode source
    ) {

        JsonNode retained = source
                .path("retainedNotices");
        int groups = retained
                .size();
        int files = 0;
        int lines = 0;

        for (JsonNode group : retained) {
            files += group
                    .path("paths")
                    .size();
            lines += group
                    .path("lines")
                    .size();
        }

        out
                .append("\n### ")
                .append(label(source))
                .append("\n\n");
        item(
                out,
                "Repository",
                text(source
                        .path("repository"))
        );
        item(
                out,
                "Tag",
                text(source
                        .path("tag"))
        );
        item(
                out,
                "Commit",
                text(source
                        .path("commit"))
        );
        item(
                out,
                "License",
                text(source
                        .path("license"))
        );
        item(
                out,
                "License file",
                text(source
                        .path("licenseFile")
                        .path("path"))
        );
        item(
                out,
                "NOTICE template",
                text(source
                        .path("noticeTemplate")
                        .path("path"))
        );
        item(
                out,
                "Collected from",
                text(source
                        .path("collectedFrom"))
        );
        item(
                out,
                "Official link",
                text(source
                        .path("officialLinkEvidence"))
        );
        out
                .append("- Source snapshots: ")
                .append(source
                        .path("sourceSnapshotIds")
                        .size())
                .append("\n\n#### Retained notices\n\n")
                .append(groups)
                .append(" groups, ")
                .append(files)
                .append(" files, ")
                .append(lines)
                .append(" lines. The lines are kept byte for byte in the Pack meta `sources[].retainedNotices`.\n");

        int number = 0;

        for (JsonNode group : retained) {
            number++;
            out
                    .append("\n- Group ")
                    .append(number)
                    .append(": ")
                    .append(group
                            .path("lines")
                            .size())
                    .append(" lines, ")
                    .append(group
                            .path("paths")
                            .size())
                    .append(" files\n");

            for (JsonNode path : group
                    .path("paths")) {
                out
                        .append("  - `")
                        .append(text(path))
                        .append("`\n");
            }
        }
    }

    // 값이 있을 때만 쓰는 목록 한 줄
    private static void item(
            StringBuilder out,
            String name,
            String value
    ) {

        if (value
                .isEmpty()) {
            return;
        }

        out
                .append("- ")
                .append(name)
                .append(": ")
                .append(value)
                .append('\n');
    }

    // 원문 그대로의 코드 블록, 원문이 없으면 안내 문장
    private static void block(
            StringBuilder out,
            String text,
            String missing
    ) {

        if (text
                .isEmpty()) {
            out
                    .append(missing)
                    .append('\n');

            return;
        }

        String fence = fence(text);

        out
                .append(fence)
                .append("text\n")
                .append(text);

        if (!text
                .endsWith("\n")) {
            out
                    .append('\n');
        }

        out
                .append(fence)
                .append('\n');
    }

    // 원문 안 가장 긴 backtick 연속보다 긴 울타리, 최소 세 개
    private static String fence(String text) {

        int longest = 0;
        Matcher run = BACKTICKS
                .matcher(text);

        while (run
                .find()) {
            longest = Math
                    .max(
                            longest,
                            run
                                    .group()
                                    .length()
                    );
        }

        return "`"
                .repeat(Math
                        .max(
                                MIN_FENCE,
                                longest + 1
                        ));
    }

    // 출처 버전 제목, project와 exactVersion
    private static String label(JsonNode source) {

        return text(source
                .path("project")) + " " + text(source
                        .path("exactVersion"));
    }

    // 빈 문구 대신 쓰는 표시
    private static String orNone(String text) {

        return text
                .isEmpty()
                        ? "Not recorded."
                        : text;
    }

    // 문자열 노드의 값, 문자열이 아니면 빈 문자열
    private static String text(JsonNode node) {

        return node
                .isString()
                        ? node
                                .asString()
                        : "";
    }

    // 키 하나의 JSON, 없거나 읽을 수 없으면 MissingNode
    private static JsonNode json(
            Map<String, String> meta,
            PackMetaKey key
    ) {

        String value = meta
                .get(key
                        .key());

        if (value == null) {
            return MissingNode
                    .getInstance();
        }

        try {
            return JSON_MAPPER
                    .readTree(value);
        } catch (JacksonException exception) {
            return MissingNode
                    .getInstance();
        }
    }
}
