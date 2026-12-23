package io.github.kangwooju.doclens.pipeline.pack.helper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.core.pack.dto.PackSection;
import io.github.kangwooju.doclens.pipeline.pack.BuildFixtures;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalCopy;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;

@DisplayName("원본 알림 줄 추출과 출처 기록 조립")
class LegalNoticeHelperTests {

    // 상류 Java 예시의 라이선스 머리말
    private static final String HEADER = """
            /*
             * Copyright 2012-present the original author or authors.
             *
             * Licensed under the Apache License, Version 2.0 (the "License");
             * you may not use this file except in compliance with the License.
             */
            """;

    // 머리말 없이 include되는 예시 경로
    private static final String JAVA_ONLY = ParseFixtures.RAW_ROOT
            + "documentation/spring-boot-docs/src/main/java/org/springframework/boot/docs/sample/code/javaonly/JavaOnly.java";

    private final LegalNoticeHelper helper = new LegalNoticeHelper();

    @Test
    @DisplayName("알림 줄이 든 첫 블록 주석은 빈 줄까지 블록 전체, 그 밖의 알림 줄은 그 줄만, 원문 순서")
    void keepsHeaderBlockAndOtherLines() {

        String source = "\n" + HEADER + "\npackage demo;\n\n// All rights reserved by nobody\nclass Demo {\n}\n";

        assertEquals(
                List
                        .of(
                                "/*",
                                " * Copyright 2012-present the original author or authors.",
                                " *",
                                " * Licensed under the Apache License, Version 2.0 (the \"License\");",
                                " * you may not use this file except in compliance with the License.",
                                " */",
                                "// All rights reserved by nobody"
                        ),
                helper
                        .notices(bytes(source))
        );
    }

    @Test
    @DisplayName("셸 실행 줄 뒤 # 머리말과 // 머리말은 접두어가 이어지는 줄까지, CRLF 줄 끝은 줄에 넣지 않음")
    void keepsLineCommentHeaders() {

        assertEquals(
                List
                        .of(
                                "# SPDX-License-Identifier: Apache-2.0",
                                "# second line"
                        ),
                helper
                        .notices(bytes("#!/bin/sh\r\n# SPDX-License-Identifier: Apache-2.0\r\n# second line\r\necho hi\r\n"))
        );
        assertEquals(
                List
                        .of(
                                "// Copyright 2026 someone",
                                "//"
                        ),
                helper
                        .notices(bytes("// Copyright 2026 someone\n//\nint x;\n"))
        );
    }

    @Test
    @DisplayName("알림 줄이 없는 머리말은 남기지 않고, 닫히지 않은 블록 주석은 50줄까지만 머리말")
    void skipsHeaderWithoutNotice() {

        StringBuilder open = new StringBuilder("/*\n");

        for (int index = 0; index < 60; index++) {
            open
                    .append(" * line ")
                    .append(index)
                    .append('\n');
        }

        open
                .append(" * Copyright late\n");

        assertEquals(
                List
                        .of(),
                helper
                        .notices(bytes("/*\n * plain comment\n */\nclass A {\n}\n"))
        );
        assertEquals(
                List
                        .of(" * Copyright late"),
                helper
                        .notices(bytes(open
                                .toString()))
        );
    }

    @Test
    @DisplayName("같은 줄 목록의 파일은 한 항목으로 묶고 paths는 code point 순, 항목은 첫 경로 순, 빈 목록은 뺌")
    void groupsSameLines() {

        Map<String, List<String>> byPath = new LinkedHashMap<>();
        byPath
                .put(
                        "b/Two.java",
                        List
                                .of("Copyright A")
                );
        byPath
                .put(
                        "c/Three.java",
                        List
                                .of("Copyright B")
                );
        byPath
                .put(
                        "a/One.java",
                        List
                                .of("Copyright A")
                );
        byPath
                .put(
                        "d/None.java",
                        List
                                .of()
                );

        assertEquals(
                List
                        .of(
                                Map
                                        .of(
                                                "lines",
                                                List
                                                        .of("Copyright A"),
                                                "paths",
                                                List
                                                        .of(
                                                                "a/One.java",
                                                                "b/Two.java"
                                                        )
                                        ),
                                Map
                                        .of(
                                                "lines",
                                                List
                                                        .of("Copyright B"),
                                                "paths",
                                                List
                                                        .of("c/Three.java")
                                        )
                        ),
                helper
                        .retained(byPath)
        );
        assertEquals(
                "docs/A.java",
                helper
                        .path(
                                "https://raw.githubusercontent.com/o/r/abc/docs/A.java",
                                "abc"
                        )
        );
        assertEquals(
                "https://example.org/x",
                helper
                        .path(
                                "https://example.org/x",
                                "abc"
                        )
        );
    }

    @Test
    @DisplayName("태그 없는 include의 라이선스 머리말은 청크에 그대로 들어가고, include 원본까지 보면 위반 없음, 문서 원본만 보면 위반")
    void untaggedIncludeHeaderIsPreserved() {

        Map<String, SourceDocument> includes = new TreeMap<>(ParseFixtures
                .asciidocIncludes());
        SourceDocument original = includes
                .get(JAVA_ONLY);
        byte[] withHeader = bytes(HEADER + "\n" + new String(
                original
                        .rawBytes(),
                StandardCharsets.UTF_8
        ));
        includes
                .put(
                        JAVA_ONLY,
                        new SourceDocument(
                                original
                                        .documentId(),
                                original
                                        .project(),
                                original
                                        .exactVersion(),
                                original
                                        .documentType(),
                                original
                                        .canonicalUrl(),
                                original
                                        .originalUrl(),
                                original
                                        .finalUrl(),
                                original
                                        .sourceSnapshotId(),
                                sha256(withHeader),
                                withHeader
                        )
                );
        SourceDocument page = ParseFixtures
                .asciidocPage("sample.adoc");
        PackDocument document = BuildFixtures
                .chunkService()
                .chunk(ParseFixtures
                        .asciidocService()
                        .parse(
                                page,
                                includes
                        ));
        List<String> texts = new ArrayList<>();

        for (PackSection section : document
                .sections()) {
            for (PackChunk chunk : section
                    .chunks()) {
                texts
                        .add(chunk
                                .content());
            }
        }

        assertTrue(String
                .join(
                        "\n",
                        texts
                )
                .contains(" * Copyright 2012-present the original author or authors."));
        assertEquals(
                List
                        .of(),
                helper
                        .unpreserved(
                                texts,
                                List
                                        .of(
                                                page
                                                        .rawBytes(),
                                                withHeader
                                        ),
                                ""
                        )
        );
        assertEquals(
                List
                        .of(
                                " * Copyright 2012-present the original author or authors.",
                                " * Licensed under the Apache License, Version 2.0 (the \"License\");"
                        ),
                helper
                        .unpreserved(
                                texts,
                                List
                                        .of(page
                                                .rawBytes()),
                                ""
                        )
        );
    }

    @Test
    @DisplayName("복제 조건 문단은 고정본과 줄바꿈만 다른 한 줄이면 보존으로 보고, 다른 글자나 다른 알림 줄은 그대로 위반")
    void acceptsCopyTermsJoinedIntoOneLine() {

        String terms = "Copies of this document may be made,\nprovided that each\ncopy contains the Copyright Notice.\n";
        String joined = "Copies of this document may be made, provided that each copy contains the Copyright Notice.";
        String changed = "Copies of this document may be made, provided that a copy contains the Copyright Notice.";
        String other = "Copyright 2002-2026 someone else.";
        List<byte[]> sources = List
                .of(terms
                        .getBytes(StandardCharsets.UTF_8));

        assertEquals(
                List
                        .of(
                                changed,
                                other
                        ),
                helper
                        .unpreserved(
                                List
                                        .of(
                                                "Intro\n\n" + joined,
                                                changed + "\n" + other
                                        ),
                                sources,
                                terms
                        )
        );
        assertEquals(
                List
                        .of(joined),
                helper
                        .unpreserved(
                                List
                                        .of(joined),
                                sources,
                                ""
                        )
        );
    }

    @Test
    @DisplayName("원본의 &#169; 줄은 ©로 바뀐 글만 보존으로 보고, 연도가 다르면 위반")
    void acceptsCopyrightSign() {

        assertEquals(
                List
                        .of("Copyright © 2012-2024"),
                helper
                        .unpreserved(
                                List
                                        .of("Copyright © 2012-2023\n\nCopyright © 2012-2024"),
                                List
                                        .of("Copyright &#169; 2012-2023\n"
                                                .getBytes(StandardCharsets.UTF_8)),
                                ""
                        )
        );
    }

    @Test
    @DisplayName("NOTICE 틀은 상류 빌드와 같이 version과 license 자리만 채움")
    void rendersNoticeTemplate() {

        assertEquals(
                "Spring Boot 4.1.2\nCopyright (c) 2012-2026 VMware, Inc.\n\nThis product is licensed to you under the Apache License, Version 2.0\n(the \"License\").",
                helper
                        .render(
                                "Spring Boot ${version}\nCopyright (c) 2012-2026 VMware, Inc.\n\nThis product is licensed to you under the ${license}\n(the \"License\").",
                                "4.1.2",
                                "Apache License, Version 2.0",
                                ""
                        )
        );
    }

    @Test
    @DisplayName("copyright 자리는 고정본 연도가 있을 때만 채우고, 연도가 없으면 틀 그대로 둠")
    void rendersCopyrightYearOnlyWhenPinned() {

        String template = "Spring Framework ${version}\nCopyright (c) 2002-${copyright} Broadcom Inc.";

        assertEquals(
                "Spring Framework 7.1.0\nCopyright (c) 2002-2026 Broadcom Inc.",
                helper
                        .render(
                                template,
                                "7.1.0",
                                "Apache License, Version 2.0",
                                "2026"
                        )
        );
        assertEquals(
                "Spring Framework 7.1.0\nCopyright (c) 2002-${copyright} Broadcom Inc.",
                helper
                        .render(
                                template,
                                "7.1.0",
                                "Apache License, Version 2.0",
                                ""
                        )
        );
    }

    @Test
    @DisplayName("복제 조건 문단이 고정된 출처만 sources 항목에 documentCopyTerms를 두고, rendered에 연도를 채움")
    void addsDocumentCopyTermsOnlyWhenPinned() {

        Map<String, Object> framework = helper
                .source(
                        "spring-framework",
                        "7.1.0",
                        copy(
                                "2026",
                                "Copies of this document may be made for your own use.\n"
                        ),
                        "Apache License, Version 2.0",
                        Map
                                .of(),
                        List
                                .of()
                );
        Map<String, Object> plain = helper
                .source(
                        "spring-framework",
                        "7.1.0",
                        copy(
                                "",
                                ""
                        ),
                        "Apache License, Version 2.0",
                        Map
                                .of(),
                        List
                                .of()
                );

        assertEquals(
                Map
                        .of(
                                "path",
                                "framework-docs/modules/ROOT/pages/index.adoc",
                                "sha256",
                                "t",
                                "text",
                                "Copies of this document may be made for your own use.\n"
                        ),
                framework
                        .get("documentCopyTerms")
        );
        assertEquals(
                "Spring Framework 7.1.0 2002-2026",
                ((Map<?, ?>) framework
                        .get("noticeTemplate"))
                        .get("rendered")
        );
        assertFalse(plain
                .containsKey("documentCopyTerms"));
    }

    // 연도와 복제 조건 문단 글을 정한 Framework 고정본
    private static LegalCopy copy(
            String copyrightYear,
            String copyTermsText
    ) {

        return new LegalCopy(
                "spring-framework",
                "7.1.0",
                "https://github.com/spring-projects/spring-framework",
                "v7.1.0",
                "f2e4863de60e6a20e827a0aa3c524ffb3ae96ad4",
                "Apache-2.0",
                "LICENSE.txt",
                "a",
                "a",
                "license text",
                "framework-docs/src/docs/dist/notice.txt",
                "n",
                "n",
                "Spring Framework ${version} 2002-${copyright}",
                copyrightYear,
                copyTermsText
                        .isEmpty() ? "" : "framework-docs/modules/ROOT/pages/index.adoc",
                copyTermsText
                        .isEmpty() ? "" : "t",
                copyTermsText
        );
    }

    // UTF-8 bytes
    private static byte[] bytes(String text) {

        return text
                .getBytes(StandardCharsets.UTF_8);
    }

    // bytes의 sha256: 접두 hex
    private static String sha256(byte[] bytes) {

        try {
            return "sha256:" + HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
