package io.github.kangwooju.doclens.pipeline.pack.helper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalCopy;

/**
 * 원본의 저작권, 라이선스 알림 줄 추출과 Pack 메타 출처 기록 값 조립
 * 알림 줄은 표지 문자열 하나를 포함한 줄, 머리말 블록에 알림 줄이 있으면 블록 전체
 */
@Component
public class LegalNoticeHelper {

    /** 알림 줄 표지 */
    public static final List<String> MARKERS = List
            .of(
                    "Copyright",
                    "Licensed under",
                    "SPDX-License-Identifier",
                    "All rights reserved"
            );

    /** 머리말 블록 최대 줄 수 */
    public static final int HEADER_MAX_LINES = 50;

    /** 고정본이 있는 출처의 수집 host */
    public static final String COLLECTED_FROM = "raw.githubusercontent.com";

    /** 원본 bytes의 UTF-8 줄, 줄 끝 LF와 그 앞 CR 제외 */
    public List<String> lines(byte[] raw) {

        String text = new String(
                raw,
                StandardCharsets.UTF_8
        );
        List<String> lines = new ArrayList<>();
        int start = 0;
        int length = text
                .length();

        while (start < length) {
            int end = text
                    .indexOf(
                            '\n',
                            start
                    );
            int next = end < 0 ? length : end + 1;
            int stop = end < 0 ? length : end;

            if (stop > start && text
                    .charAt(stop - 1) == '\r') {
                stop--;
            }

            lines
                    .add(text
                            .substring(
                                    start,
                                    stop
                            ));
            start = next;
        }

        return lines;
    }

    /** 표지 문자열 하나라도 포함한 줄 여부 */
    public boolean noticeLine(String line) {

        for (String marker : MARKERS) {
            if (line
                    .contains(marker)) {
                return true;
            }
        }

        return false;
    }

    /** 원본 하나에서 남길 줄, 알림 줄이 든 첫 주석 블록 전체와 그 밖의 알림 줄, 원문 순서 */
    public List<String> notices(byte[] raw) {

        List<String> lines = lines(raw);
        int size = lines
                .size();
        int start = 0;

        while (start < size && (lines
                .get(start)
                .isBlank() || lines
                        .get(start)
                        .startsWith("#!"))) {
            start++;
        }

        int end = headerEnd(
                lines,
                start
        );
        boolean keepHeader = false;

        for (int index = start; index < end; index++) {
            if (noticeLine(lines
                    .get(index))) {
                keepHeader = true;
            }
        }

        List<String> notices = new ArrayList<>();

        for (int index = 0; index < size; index++) {
            String line = lines
                    .get(index);
            boolean inHeader = index >= start && index < end;

            if (inHeader ? keepHeader : noticeLine(line)) {
                notices
                        .add(line);
            }
        }

        return notices;
    }

    /**
     * 청크 글의 알림 줄 중 원본 파일 어느 줄과도 같지 않은 줄, 처음 나온 순서, 중복 없음
     * AsciiDoc 변환이 문단을 한 줄로 합치므로 고정한 복제 조건 문단은 줄바꿈을 공백 하나로 바꾼 한 줄도 같은 줄로 봄
     * copyTerms가 빈 글이면 원본 줄만 비교, 원본 줄의 &#169;는 변환 결과처럼 ©로 바꾼 줄도 같은 줄로 봄
     */
    public List<String> unpreserved(
            List<String> chunkTexts,
            List<byte[]> sources,
            String copyTerms
    ) {

        Set<String> available = new HashSet<>();

        for (byte[] source : sources) {
            for (String line : lines(source)) {
                available
                        .add(line);
                available
                        .add(line
                                .replace(
                                        "&#169;",
                                        "©"
                                ));
            }
        }

        if (!copyTerms
                .isEmpty()) {
            available
                    .add(String
                            .join(
                                    " ",
                                    lines(copyTerms
                                            .getBytes(StandardCharsets.UTF_8))
                            ));
        }

        Set<String> missing = new LinkedHashSet<>();

        for (String text : chunkTexts) {
            for (String line : lines(text
                    .getBytes(StandardCharsets.UTF_8))) {
                if (noticeLine(line) && !available
                        .contains(line)) {
                    missing
                            .add(line);
                }
            }
        }

        return List
                .copyOf(missing);
    }

    /**
     * 경로별 줄 목록 중 빈 목록을 빼고 같은 줄 목록끼리 묶은 retainedNotices
     * 항목은 lines와 code point 순 paths, 항목 순서는 paths 첫 값 code point 순
     */
    public List<Map<String, Object>> retained(Map<String, List<String>> linesByPath) {

        Map<List<String>, List<String>> groups = new LinkedHashMap<>();

        for (Map.Entry<String, List<String>> entry : linesByPath
                .entrySet()) {
            if (entry
                    .getValue()
                    .isEmpty()) {
                continue;
            }

            groups
                    .computeIfAbsent(
                            List
                                    .copyOf(entry
                                            .getValue()),
                            lines -> new ArrayList<>()
                    )
                    .add(entry
                            .getKey());
        }

        List<Map<String, Object>> retained = new ArrayList<>();

        for (Map.Entry<List<String>, List<String>> group : groups
                .entrySet()) {
            List<String> paths = new ArrayList<>(group
                    .getValue());
            paths
                    .sort(CanonicalJson::compareCodePoints);
            retained
                    .add(Map
                            .of(
                                    "lines",
                                    group
                                            .getKey(),
                                    "paths",
                                    List
                                            .copyOf(paths)
                            ));
        }

        retained
                .sort((left, right) -> CanonicalJson
                        .compareCodePoints(
                                firstPath(left),
                                firstPath(right)
                        ));

        return retained;
    }

    /** URL에서 고정 커밋 뒤 저장소 경로, 커밋이 없거나 URL에 없으면 URL 그대로 */
    public String path(
            String url,
            String commit
    ) {

        if (commit == null || commit
                .isEmpty()) {
            return url;
        }

        String marker = "/" + commit + "/";
        int index = url
                .indexOf(marker);

        return index < 0 ? url : url
                .substring(index + marker
                        .length());
    }

    /**
     * 출처 버전 하나의 sources 항목
     * 고정본이 없으면 project, exactVersion, retainedNotices, sourceSnapshotIds만
     * 복제 조건 문단이 고정된 출처는 documentCopyTerms(path, sha256, text)도 둠
     * noticesByUrl은 원본 URL별 알림 줄, 경로는 고정 커밋 뒤 부분
     */
    public Map<String, Object> source(
            String project,
            String exactVersion,
            LegalCopy copy,
            String licenseName,
            Map<String, List<String>> noticesByUrl,
            List<String> sourceSnapshotIds
    ) {

        String commit = copy == null ? null : copy
                .commit();
        Map<String, List<String>> byPath = new HashMap<>();

        for (Map.Entry<String, List<String>> entry : noticesByUrl
                .entrySet()) {
            byPath
                    .put(
                            path(
                                    entry
                                            .getKey(),
                                    commit
                            ),
                            entry
                                    .getValue()
                    );
        }

        List<String> snapshotIds = new ArrayList<>(sourceSnapshotIds);
        snapshotIds
                .sort(CanonicalJson::compareCodePoints);

        Map<String, Object> source = new HashMap<>();
        source
                .put(
                        "project",
                        project
                );
        source
                .put(
                        "exactVersion",
                        exactVersion
                );
        source
                .put(
                        "retainedNotices",
                        retained(byPath)
                );
        source
                .put(
                        "sourceSnapshotIds",
                        List
                                .copyOf(snapshotIds)
                );

        if (copy == null) {
            return source;
        }

        source
                .put(
                        "repository",
                        copy
                                .repository()
                );
        source
                .put(
                        "tag",
                        copy
                                .tag()
                );
        source
                .put(
                        "commit",
                        copy
                                .commit()
                );
        source
                .put(
                        "license",
                        copy
                                .license()
                );
        source
                .put(
                        "licenseFile",
                        Map
                                .of(
                                        "path",
                                        copy
                                                .licensePath(),
                                        "sha256",
                                        copy
                                                .licenseSha256()
                                )
                );
        source
                .put(
                        "noticeTemplate",
                        Map
                                .of(
                                        "path",
                                        copy
                                                .noticePath(),
                                        "sha256",
                                        copy
                                                .noticeSha256(),
                                        "text",
                                        copy
                                                .noticeText(),
                                        "rendered",
                                        render(
                                                copy
                                                        .noticeText(),
                                                exactVersion,
                                                licenseName == null ? copy
                                                        .license() : licenseName,
                                                copy
                                                        .copyrightYear()
                                        )
                                )
                );

        if (!copy
                .copyTermsText()
                .isEmpty()) {
            source
                    .put(
                            "documentCopyTerms",
                            Map
                                    .of(
                                            "path",
                                            copy
                                                    .copyTermsPath(),
                                            "sha256",
                                            copy
                                                    .copyTermsSha256(),
                                            "text",
                                            copy
                                                    .copyTermsText()
                                    )
                    );
        }

        source
                .put(
                        "collectedFrom",
                        COLLECTED_FROM
                );
        source
                .put(
                        "officialLinkEvidence",
                        copy
                                .repository() + "/releases/tag/" + copy
                                        .tag()
                );

        return source;
    }

    /** 고정본 하나의 licenses 항목 */
    public Map<String, Object> license(LegalCopy copy) {

        return Map
                .of(
                        "spdx",
                        copy
                                .license(),
                        "sha256",
                        copy
                                .licenseSha256(),
                        "text",
                        copy
                                .licenseText()
                );
    }

    /**
     * 상류 빌드와 같이 NOTICE 틀의 version, license 자리 채우기
     * copyright 자리는 고정본 연도가 있을 때만 채움, 상류는 빌드 시각 연도라 태그 GitHub 릴리스 연도로 고정
     */
    public String render(
            String template,
            String version,
            String licenseName,
            String copyrightYear
    ) {

        String rendered = template
                .replace(
                        "${version}",
                        version
                )
                .replace(
                        "${license}",
                        licenseName
                );

        return copyrightYear
                .isEmpty() ? rendered : rendered
                        .replace(
                                "${copyright}",
                                copyrightYear
                        );
    }

    // retainedNotices 항목의 첫 경로
    private static String firstPath(Map<String, Object> entry) {

        return ((List<?>) entry
                .get("paths"))
                .getFirst()
                .toString();
    }

    // 첫 주석 블록의 끝(제외), /*는 */가 든 줄까지, //와 #은 접두어가 이어지는 줄까지, 최대 50줄, 주석이 아니면 start
    private static int headerEnd(
            List<String> lines,
            int start
    ) {

        int size = lines
                .size();

        if (start >= size) {
            return start;
        }

        int limit = Math
                .min(
                        size,
                        start + HEADER_MAX_LINES
                );
        String first = lines
                .get(start)
                .stripLeading();

        if (first
                .startsWith("/*")) {
            for (int index = start; index < limit; index++) {
                if (lines
                        .get(index)
                        .contains("*/")) {
                    return index + 1;
                }
            }

            return limit;
        }

        String prefix = first
                .startsWith("//") ? "//" : first
                        .startsWith("#") ? "#" : null;

        if (prefix == null) {
            return start;
        }

        int end = start;

        while (end < limit && lines
                .get(end)
                .stripLeading()
                .startsWith(prefix)) {
            end++;
        }

        return end;
    }
}
