package io.github.kangwooju.doclens.mcp.notice;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.core.pack.dto.PackLegal;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;

/**
 * 출처 기록 resource 시험용 Pack 두 개
 * 출처 기록 키가 없는 예전 Pack 4.0.0과 출처 기록이 있는 새 Pack 4.1.2
 */
public final class NoticePacks {

    /** 예전 Pack packId */
    public static final String OLD_PACK_ID = "spring-boot-4.0.0-test";

    /** 예전 Pack buildId */
    public static final String OLD_BUILD_ID = "11111111-1111-4111-8111-111111111111";

    /** 새 Pack packId */
    public static final String NEW_PACK_ID = "spring-boot-4.1.2-test";

    /** 새 Pack buildId */
    public static final String NEW_BUILD_ID = "22222222-2222-4222-8222-222222222222";

    /** 새 Pack에 넣는 채운 NOTICE */
    public static final String RENDERED_NOTICE = "Spring Boot 4.1.2\nCopyright (c) 2012-2026 Broadcom, Inc. or its affiliates.\n\n"
            + "This product is licensed to you under the Apache License, Version 2.0.\n";

    /** 새 Pack에 넣는 문서 복제 조건 문단 */
    public static final String COPY_TERMS = "Copies of this document may be made for your own use.\n";

    /** 새 Pack에 넣는 라이선스 전문, 코드 울타리 시험용 backtick 연속 포함 */
    public static final String LICENSE_TEXT = "Apache License\nVersion 2.0, January 2004\n```quoted```\n";

    /** 새 Pack에 넣는 변경 문구 */
    public static final String MODIFICATIONS = "Converted from AsciiDoc, split into sections and chunks by DocLens.";

    /** 새 Pack에 넣는 고지 문구 */
    public static final String DISCLAIMER = "DocLens is not affiliated with the Spring project.";

    // 정적 도우미 전용
    private NoticePacks() {
    }

    /** cacheRoot 아래 예전 Pack과 새 Pack 설치 */
    public static void install(Path cacheRoot) {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .buildId(OLD_BUILD_ID)
                                .document("overview")
                                .chunk("Spring Boot overview")
                );
        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .version("4.1.2")
                                .buildId(NEW_BUILD_ID)
                                .legal(legal())
                                .document("overview")
                                .chunk("Spring Boot overview")
                );
    }

    /** 출처 버전 하나, 원본 알림 묶음 둘(파일 셋, 줄 넷), 라이선스 하나의 출처 기록 */
    public static PackLegal legal() {

        return new PackLegal(
                List
                        .of(Map
                                .ofEntries(
                                        Map
                                                .entry(
                                                        "project",
                                                        "spring-boot"
                                                ),
                                        Map
                                                .entry(
                                                        "exactVersion",
                                                        "4.1.2"
                                                ),
                                        Map
                                                .entry(
                                                        "repository",
                                                        "https://github.com/spring-projects/spring-boot"
                                                ),
                                        Map
                                                .entry(
                                                        "tag",
                                                        "v4.1.2"
                                                ),
                                        Map
                                                .entry(
                                                        "commit",
                                                        "634e6fd6bc2e475d745c0bdceb8e775864f7f2ec"
                                                ),
                                        Map
                                                .entry(
                                                        "license",
                                                        "Apache-2.0"
                                                ),
                                        Map
                                                .entry(
                                                        "licenseFile",
                                                        Map
                                                                .of(
                                                                        "path",
                                                                        "LICENSE.txt",
                                                                        "sha256",
                                                                        "sha256:license"
                                                                )
                                        ),
                                        Map
                                                .entry(
                                                        "noticeTemplate",
                                                        Map
                                                                .of(
                                                                        "path",
                                                                        "buildSrc/NOTICE.txt",
                                                                        "sha256",
                                                                        "sha256:notice",
                                                                        "text",
                                                                        "Spring Boot ${version}\n",
                                                                        "rendered",
                                                                        RENDERED_NOTICE
                                                                )
                                        ),
                                        Map
                                                .entry(
                                                        "documentCopyTerms",
                                                        Map
                                                                .of(
                                                                        "path",
                                                                        "docs/index.adoc",
                                                                        "sha256",
                                                                        "terms",
                                                                        "text",
                                                                        COPY_TERMS
                                                                )
                                        ),
                                        Map
                                                .entry(
                                                        "retainedNotices",
                                                        List
                                                                .of(
                                                                        Map
                                                                                .of(
                                                                                        "lines",
                                                                                        List
                                                                                                .of(
                                                                                                        "/*",
                                                                                                        " * Copyright 2012-present the original author or authors.",
                                                                                                        " */"
                                                                                                ),
                                                                                        "paths",
                                                                                        List
                                                                                                .of(
                                                                                                        "docs/a/Example.java",
                                                                                                        "docs/b/Example.kt"
                                                                                                )
                                                                                ),
                                                                        Map
                                                                                .of(
                                                                                        "lines",
                                                                                        List
                                                                                                .of("# SPDX-License-Identifier: Apache-2.0"),
                                                                                        "paths",
                                                                                        List
                                                                                                .of("docs/c/run.sh")
                                                                                )
                                                                )
                                        ),
                                        Map
                                                .entry(
                                                        "sourceSnapshotIds",
                                                        List
                                                                .of(TestPacks
                                                                        .id("source-snapshot"))
                                                ),
                                        Map
                                                .entry(
                                                        "collectedFrom",
                                                        "raw.githubusercontent.com"
                                                ),
                                        Map
                                                .entry(
                                                        "officialLinkEvidence",
                                                        "https://github.com/spring-projects/spring-boot/releases/tag/v4.1.2"
                                                )
                                )),
                List
                        .of(Map
                                .of(
                                        "spdx",
                                        "Apache-2.0",
                                        "sha256",
                                        "sha256:license",
                                        "text",
                                        LICENSE_TEXT
                                )),
                "sha256:digest",
                MODIFICATIONS,
                DISCLAIMER
        );
    }
}
