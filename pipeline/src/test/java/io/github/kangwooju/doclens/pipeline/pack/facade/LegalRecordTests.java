package io.github.kangwooju.doclens.pipeline.pack.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.policy.ProcessingConfigPolicy;
import io.github.kangwooju.doclens.pipeline.pack.store.LegalCopyStore;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.testsupport.PackRequestFixtures;
import io.github.kangwooju.doclens.testsupport.PostgresTestConfiguration;

/**
 * Pack 메타 출처 기록, 고정본과 원본 알림 줄로 만든 sources와 licenses, 처리 설정 고정 문구
 * 출처 기록 키에는 Build마다 달라지는 값이 없어 같은 입력의 두 Build는 논리 내용 해시가 같음
 */
@SpringBootTest
@Import(PostgresTestConfiguration.class)
@DisplayName("Pack 메타 출처 기록")
class LegalRecordTests {

    // 원본 첫 줄에 저작권 줄을 둔 문서 URL
    private static final String NOTICED_URL = PackRequestFixtures.BASE_URL + "noticed.html";

    // 저작권 줄
    private static final String NOTICE_LINE = "<!-- Copyright 2012-present the original author or authors. -->";

    @TempDir
    static Path objectRoot;

    @Autowired
    private PackBuildFacade facade;

    @Autowired
    private JdbcClient jdbcClient;

    // 시험 object root 지정
    @DynamicPropertySource
    static void objectRoot(DynamicPropertyRegistry registry) {

        registry
                .add(
                        "doclens.pipeline.object-root",
                        () -> objectRoot
                                .toString()
                );
    }

    // 시험마다 표와 파일 비우고 원본 쓰기
    @BeforeEach
    void prepare() throws IOException {

        reset();
    }

    @Test
    @DisplayName("같은 입력의 두 Build는 buildId만 다르고 논리 내용 해시와 출처 기록이 같음")
    void sameInputSameLogicalHash() throws Exception {

        BuildResult first = facade
                .build(PackRequestFixtures
                        .request(sources()));
        Map<String, String> firstMeta = legalMeta(first);

        reset();

        BuildResult second = facade
                .build(PackRequestFixtures
                        .request(sources()));

        assertEquals(
                BuildStatus.SUCCEEDED,
                second
                        .status()
        );
        assertNotEquals(
                first
                        .buildId(),
                second
                        .buildId()
        );
        assertEquals(
                first
                        .pack()
                        .logicalContentSha256(),
                second
                        .pack()
                        .logicalContentSha256()
        );
        assertEquals(
                firstMeta,
                legalMeta(second)
        );
    }

    @Test
    @DisplayName("출처 기록은 고정본 LICENSE 전문과 NOTICE 틀, 채운 NOTICE, 원본 알림 줄 묶음, 처리 설정 고정 문구, legalDigest는 출처 버전 고정본 요약값")
    void recordsSources() throws Exception {

        BuildResult result = facade
                .build(PackRequestFixtures
                        .request(sources()));
        Map<String, String> meta = legalMeta(result);
        LegalCopyStore store = new LegalCopyStore();
        String license = new String(
                store
                        .files()
                        .get("spring-boot-4.1.2/LICENSE.txt"),
                StandardCharsets.UTF_8
        );
        String source = meta
                .get("sources");

        assertTrue(source
                .startsWith("[{\"collectedFrom\":\"raw.githubusercontent.com\",\"commit\":\"634e6fd6bc2e475d745c0bdceb8e775864f7f2ec\","));
        assertTrue(source
                .contains("\"rendered\":\"Spring Boot 4.1.2\\nCopyright (c) 2012-2026 VMware, Inc.\\n\\nThis product is licensed to you under the Apache License, Version 2.0\\n"));
        assertTrue(source
                .contains("\"retainedNotices\":" + CanonicalJson
                        .write(List
                                .of(Map
                                        .of(
                                                "lines",
                                                List
                                                        .of(NOTICE_LINE),
                                                "paths",
                                                List
                                                        .of(NOTICED_URL)
                                        )))));
        assertEquals(
                CanonicalJson
                        .write(List
                                .of(Map
                                        .of(
                                                "spdx",
                                                "Apache-2.0",
                                                "sha256",
                                                "7200000367e0e8b47822d563a5ddd2dd3a97cc05b32bd7dbcc7b4eeb92b76628",
                                                "text",
                                                license
                                        ))),
                meta
                        .get("licenses")
        );
        assertEquals(
                CanonicalJson
                        .write(store
                                .digest(
                                        "spring-boot",
                                        "4.1.2"
                                )),
                meta
                        .get("legalDigest")
        );
        assertNotEquals(
                CanonicalJson
                        .write(store
                                .digest()),
                meta
                        .get("legalDigest")
        );
        assertEquals(
                CanonicalJson
                        .write(ProcessingConfigPolicy
                                .modifications(
                                        null,
                                        null
                                )),
                meta
                        .get("modifications")
        );
        assertEquals(
                CanonicalJson
                        .write(ProcessingConfigPolicy.DISCLAIMER),
                meta
                        .get("disclaimer")
        );
    }

    // 표와 object root를 비우고 원본 세 개 쓰기
    private void reset() throws IOException {

        jdbcClient
                .sql("TRUNCATE pipeline.builds CASCADE")
                .update();

        try (Stream<Path> files = Files
                .walk(objectRoot)) {
            for (Path path : files
                    .sorted((left, right) -> right
                            .compareTo(left))
                    .toList()) {
                if (!path
                        .equals(objectRoot)) {
                    Files
                            .delete(path);
                }
            }
        }

        for (SourceEntry source : PackRequestFixtures
                .sources()) {
            PackRequestFixtures
                    .writeRaw(
                            objectRoot,
                            source
                    );
        }

        Path noticed = objectRoot
                .resolve("raw/spring-boot/4.1.2/noticed.html");
        Files
                .write(
                        noticed,
                        noticedBytes()
                );
    }

    // fixture 두 개와 저작권 줄을 둔 문서 하나, documentId 순
    private static List<SourceEntry> sources() {

        List<SourceEntry> sources = new ArrayList<>(PackRequestFixtures
                .sources());
        sources
                .add(new SourceEntry(
                        CanonicalJson
                                .sha256(NOTICED_URL),
                        DocumentType.REFERENCE,
                        NOTICED_URL,
                        NOTICED_URL,
                        NOTICED_URL,
                        "snap-noticed.html",
                        sha256(noticedBytes()),
                        "raw/spring-boot/4.1.2/noticed.html"
                ));
        sources
                .sort((left, right) -> CanonicalJson
                        .compareCodePoints(
                                left
                                        .documentId(),
                                right
                                        .documentId()
                        ));

        return sources;
    }

    // 저작권 줄 다음에 reference fixture를 둔 원본
    private static byte[] noticedBytes() {

        return (NOTICE_LINE + "\n" + ParseFixtures
                .html("reference.html"))
                .getBytes(StandardCharsets.UTF_8);
    }

    // Pack의 출처 기록 키 값
    private Map<String, String> legalMeta(BuildResult result) throws Exception {

        try (PackReader reader = PackReader
                .open(objectRoot
                        .resolve(result
                                .pack()
                                .objectKey()))) {
            return reader
                    .query(connection -> {
                        Map<String, String> meta = new HashMap<>();

                        try (Statement statement = connection
                                .createStatement(); ResultSet rows = statement
                                        .executeQuery("SELECT key, value FROM pack_meta WHERE key IN ('sources', 'licenses', 'legalDigest', 'modifications', 'disclaimer')")) {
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
                    });
        }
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
