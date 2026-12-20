package io.github.kangwooju.doclens.pipeline.pack.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.pipeline.chunk.service.ChunkService;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalCopy;
import io.github.kangwooju.doclens.pipeline.pack.policy.ProcessingConfigPolicy;
import io.github.kangwooju.doclens.pipeline.pack.service.ProcessingConfigService;
import io.github.kangwooju.doclens.pipeline.parse.service.DocumentParseService;
import io.github.kangwooju.doclens.pipeline.parse.store.ParserProfileStore;

@DisplayName("법적 원본 고정본과 처리 설정 hash")
class LegalCopyStoreTests {

    private final LegalCopyStore store = new LegalCopyStore();

    @Test
    @DisplayName("classpath legal 아래 Spring Boot 2.7.18 고정본 네 파일, 3.5.14, 3.5.15, 3.5.16, 4.0.9, 4.0.10, 4.0.11, 4.1.2, 4.1.3, 4.1.4, 4.2.0, 4.2.1 고정본 세 파일씩, Framework 5.3.39, 6.2.19, 7.0.11, 7.0.12, 7.1.0, 7.1.1 고정본 네 파일씩, source.json 값과 파일 sha256이 같음")
    void loadsPinnedCopies() {

        LegalCopy copy = store
                .copy(
                        "spring-boot",
                        "4.1.2"
                )
                .orElseThrow();

        assertEquals(
                List
                        .of(
                                "spring-boot-2.7.18/COPY-TERMS.txt",
                                "spring-boot-2.7.18/LICENSE.txt",
                                "spring-boot-2.7.18/NOTICE.txt",
                                "spring-boot-2.7.18/source.json",
                                "spring-boot-3.5.14/LICENSE.txt",
                                "spring-boot-3.5.14/NOTICE.txt",
                                "spring-boot-3.5.14/source.json",
                                "spring-boot-3.5.15/LICENSE.txt",
                                "spring-boot-3.5.15/NOTICE.txt",
                                "spring-boot-3.5.15/source.json",
                                "spring-boot-3.5.16/LICENSE.txt",
                                "spring-boot-3.5.16/NOTICE.txt",
                                "spring-boot-3.5.16/source.json",
                                "spring-boot-4.0.10/LICENSE.txt",
                                "spring-boot-4.0.10/NOTICE.txt",
                                "spring-boot-4.0.10/source.json",
                                "spring-boot-4.0.11/LICENSE.txt",
                                "spring-boot-4.0.11/NOTICE.txt",
                                "spring-boot-4.0.11/source.json",
                                "spring-boot-4.0.9/LICENSE.txt",
                                "spring-boot-4.0.9/NOTICE.txt",
                                "spring-boot-4.0.9/source.json",
                                "spring-boot-4.1.2/LICENSE.txt",
                                "spring-boot-4.1.2/NOTICE.txt",
                                "spring-boot-4.1.2/source.json",
                                "spring-boot-4.1.3/LICENSE.txt",
                                "spring-boot-4.1.3/NOTICE.txt",
                                "spring-boot-4.1.3/source.json",
                                "spring-boot-4.1.4/LICENSE.txt",
                                "spring-boot-4.1.4/NOTICE.txt",
                                "spring-boot-4.1.4/source.json",
                                "spring-boot-4.2.0/LICENSE.txt",
                                "spring-boot-4.2.0/NOTICE.txt",
                                "spring-boot-4.2.0/source.json",
                                "spring-boot-4.2.1/LICENSE.txt",
                                "spring-boot-4.2.1/NOTICE.txt",
                                "spring-boot-4.2.1/source.json",
                                "spring-framework-5.3.39/COPY-TERMS.txt",
                                "spring-framework-5.3.39/LICENSE.txt",
                                "spring-framework-5.3.39/NOTICE.txt",
                                "spring-framework-5.3.39/source.json",
                                "spring-framework-6.2.19/COPY-TERMS.txt",
                                "spring-framework-6.2.19/LICENSE.txt",
                                "spring-framework-6.2.19/NOTICE.txt",
                                "spring-framework-6.2.19/source.json",
                                "spring-framework-7.0.11/COPY-TERMS.txt",
                                "spring-framework-7.0.11/LICENSE.txt",
                                "spring-framework-7.0.11/NOTICE.txt",
                                "spring-framework-7.0.11/source.json",
                                "spring-framework-7.0.12/COPY-TERMS.txt",
                                "spring-framework-7.0.12/LICENSE.txt",
                                "spring-framework-7.0.12/NOTICE.txt",
                                "spring-framework-7.0.12/source.json",
                                "spring-framework-7.1.0/COPY-TERMS.txt",
                                "spring-framework-7.1.0/LICENSE.txt",
                                "spring-framework-7.1.0/NOTICE.txt",
                                "spring-framework-7.1.0/source.json",
                                "spring-framework-7.1.1/COPY-TERMS.txt",
                                "spring-framework-7.1.1/LICENSE.txt",
                                "spring-framework-7.1.1/NOTICE.txt",
                                "spring-framework-7.1.1/source.json"
                        ),
                List
                        .copyOf(store
                                .files()
                                .keySet())
        );
        assertTrue(copy
                .filesMatch());
        assertTrue(pinned(
                "3.5.16",
                "0566f6933049aca6bc5ffc6d559fffade9cd2e0c"
        ));
        assertTrue(pinned(
                "4.0.9",
                "27b9287f50b807b900e43f4c26c3335a1eb18d4d"
        ));
        assertTrue(pinned(
                "4.0.10",
                "11f15d886f9c4547ad9771675532d66640328bce"
        ));
        assertTrue(pinned(
                "4.1.3",
                "fb007e4f4f6f29ff9738eb4440b6ca3f14ced1e8"
        ));
        assertTrue(pinned(
                "4.2.0",
                "3a36e91f4d92d2e5986092baf8fa1e4848098f01"
        ));
        assertTrue(pinned(
                "4.0.11",
                "f82d519597fecc5fe1338865a5c0643061fdfcca"
        ));
        assertTrue(pinned(
                "4.1.4",
                "bbb0892ca8fe15747afd57ed9f2d7355fb475f55"
        ));
        assertTrue(pinned(
                "4.2.1",
                "7d86639408f0a37eeb3fddb484b2dc393626a5c9"
        ));
        assertTrue(pinned(
                "3.5.15",
                "c069bce9fb096f7e146695459d69bf653dece1e6"
        ));
        assertTrue(pinned(
                "3.5.14",
                "7d7b3ac12735161f9c096ce6cb415bdd9fc4a0f4"
        ));
        assertEquals(
                "634e6fd6bc2e475d745c0bdceb8e775864f7f2ec",
                copy
                        .commit()
        );
        assertEquals(
                "buildSrc/src/main/resources/org/springframework/boot/build/legal/NOTICE.txt",
                copy
                        .noticePath()
        );
        assertTrue(copy
                .noticeText()
                .startsWith("Spring Boot ${version}\n"));
        assertEquals(
                Optional
                        .empty(),
                store
                        .copy(
                                "spring-boot",
                                "9.9.9"
                        )
        );
    }

    @Test
    @DisplayName("Framework 고정본은 copyright 연도 2026과 index.adoc 복제 조건 문단을 갖고, 문단 파일이 없으면 고정본 없음, Boot는 선언 없는 문단 파일이 있어도 둘 다 빈 값")
    void loadsFrameworkCopyrightYearAndCopyTerms() {

        LegalCopy framework = store
                .copy(
                        "spring-framework",
                        "7.1.0"
                )
                .orElseThrow();
        Map<String, byte[]> withoutTerms = store
                .files();
        withoutTerms
                .remove("spring-framework-7.1.0/COPY-TERMS.txt");
        Map<String, byte[]> strayTerms = store
                .files();
        strayTerms
                .put(
                        "spring-boot-4.2.0/COPY-TERMS.txt",
                        "stray\n"
                                .getBytes(StandardCharsets.UTF_8)
                );
        LegalCopy boot = new LegalCopyStore(strayTerms)
                .copy(
                        "spring-boot",
                        "4.2.0"
                )
                .orElseThrow();

        assertTrue(framework
                .filesMatch());
        assertEquals(
                "f2e4863de60e6a20e827a0aa3c524ffb3ae96ad4",
                framework
                        .commit()
        );
        assertEquals(
                "2026",
                framework
                        .copyrightYear()
        );
        assertEquals(
                "framework-docs/modules/ROOT/pages/index.adoc",
                framework
                        .copyTermsPath()
        );
        assertEquals(
                "7aa0aa09bd89894b8141c7cda2f7a4395ea6c321da566e5fa9e1f7be5d8dcfd8",
                framework
                        .copyTermsSha256()
        );
        assertTrue(framework
                .copyTermsText()
                .startsWith("Copies of this document may be made for your own use"));
        assertTrue(framework
                .noticeText()
                .contains("2002-${copyright} Broadcom Inc."));
        assertEquals(
                Optional
                        .empty(),
                new LegalCopyStore(withoutTerms)
                        .copy(
                                "spring-framework",
                                "7.1.0"
                        )
        );
        assertEquals(
                "",
                boot
                        .copyrightYear()
        );
        assertEquals(
                "",
                boot
                        .copyTermsText()
        );
    }

    @Test
    @DisplayName("Boot 2.7.18 고정본은 commit, buildSrc 바로 아래 NOTICE 틀, legal.adoc의 복제 조건 문단, 따로 채울 연도는 없음")
    void loadsBoot2Copy() {

        LegalCopy boot = store
                .copy(
                        "spring-boot",
                        "2.7.18"
                )
                .orElseThrow();

        assertTrue(boot
                .filesMatch());
        assertEquals(
                "0c8b382d42db22b92efcf47000d0ff9ef4971629",
                boot
                        .commit()
        );
        assertEquals(
                "",
                boot
                        .copyrightYear()
        );
        assertEquals(
                "buildSrc/src/main/resources/NOTICE.txt",
                boot
                        .noticePath()
        );
        assertEquals(
                "spring-boot-project/spring-boot-docs/src/docs/asciidoc/legal.adoc",
                boot
                        .copyTermsPath()
        );
        assertTrue(boot
                .copyTermsText()
                .startsWith("Copies of this document may be made"));
    }

    @Test
    @DisplayName("Framework 7.1.1과 7.0.12 고정본은 commit, 저장소 맨 위의 고정 NOTICE와 문서 복제 조건 문단, 따로 채울 연도는 없음")
    void loadsFrameworkCopiesWithFixedNotice() {

        Map<String, String> commits = Map
                .of(
                        "7.1.1",
                        "e800fef560027f0508e7c82af2115d7efa446e13",
                        "7.0.12",
                        "e4aca3d0178eb21ff27e0da08635dd033872ba3e"
                );

        for (String version : commits.keySet()) {
            LegalCopy framework = store
                    .copy(
                            "spring-framework",
                            version
                    )
                    .orElseThrow();

            assertTrue(framework
                    .filesMatch());
            assertEquals(
                    commits
                            .get(version),
                    framework
                            .commit()
            );
            assertEquals(
                    "",
                    framework
                            .copyrightYear()
            );
            assertEquals(
                    "NOTICE",
                    framework
                            .noticePath()
            );
            assertTrue(framework
                    .noticeText()
                    .startsWith("Spring Framework\nCopyright 2002-present"));
            assertTrue(framework
                    .copyTermsText()
                    .startsWith("Copies of this document may be made"));
        }
    }

    @Test
    @DisplayName("Framework 5.3.39 고정본은 commit, copyright 연도 2024, 문서 폴더의 고지 원본과 5.3 문구의 복제 조건 문단")
    void loadsFramework5Copy() {

        LegalCopy framework = store
                .copy(
                        "spring-framework",
                        "5.3.39"
                )
                .orElseThrow();

        assertTrue(framework
                .filesMatch());
        assertEquals(
                "f1b128b88d734670b4e1842e9ecf41f5252c778d",
                framework
                        .commit()
        );
        assertEquals(
                "2024",
                framework
                        .copyrightYear()
        );
        assertEquals(
                "src/docs/dist/notice.txt",
                framework
                        .noticePath()
        );
        assertEquals(
                "src/docs/asciidoc/index.adoc",
                framework
                        .copyTermsPath()
        );
        assertTrue(framework
                .copyTermsText()
                .contains("copy contains this Copyright Notice"));
    }

    @Test
    @DisplayName("legal 아래 파일 한 바이트를 바꾸거나 파일을 더하면 고정본 요약값과 처리 설정 hash가 바뀜, 같은 내용이면 같음")
    void legalChangeChangesConfigHash() {

        Map<String, byte[]> changed = store
                .files();
        byte[] notice = changed
                .get("spring-boot-4.1.2/NOTICE.txt");
        notice[notice.length - 1] = '!';
        changed
                .put(
                        "spring-boot-4.1.2/NOTICE.txt",
                        notice
                );
        Map<String, byte[]> added = store
                .files();
        added
                .put(
                        "spring-framework-7.0.0/source.json",
                        "{}"
                                .getBytes(StandardCharsets.UTF_8)
                );
        LegalCopyStore changedStore = new LegalCopyStore(changed);

        assertEquals(
                store
                        .digest(),
                new LegalCopyStore(store
                        .files())
                        .digest()
        );
        assertEquals(
                hash(store),
                hash(new LegalCopyStore(store
                        .files()))
        );
        assertNotEquals(
                hash(store),
                hash(changedStore)
        );
        assertNotEquals(
                hash(store),
                hash(new LegalCopyStore(added))
        );
        assertFalse(changedStore
                .copy(
                        "spring-boot",
                        "4.1.2"
                )
                .orElseThrow()
                .filesMatch());
    }

    @Test
    @DisplayName("버전별 고정본 요약값은 그 버전 디렉터리 파일만 반영, 다른 버전 디렉터리를 더하거나 바꿔도 같고 전체 요약값만 바뀜")
    void versionDigestCoversOnlyItsDirectory() {

        Map<String, byte[]> only412 = new TreeMap<>();

        for (Map.Entry<String, byte[]> entry : store
                .files()
                .entrySet()) {
            if (entry
                    .getKey()
                    .startsWith("spring-boot-4.1.2/")) {
                only412
                        .put(
                                entry
                                        .getKey(),
                                entry
                                        .getValue()
                        );
            }
        }

        LegalCopyStore before = new LegalCopyStore(only412);
        Map<String, byte[]> changed = store
                .files();
        byte[] notice = changed
                .get("spring-boot-3.5.16/NOTICE.txt");
        notice[notice.length - 1] = '!';
        LegalCopyStore changedStore = new LegalCopyStore(changed);

        assertEquals(
                before
                        .digest(),
                before
                        .digest(
                                "spring-boot",
                                "4.1.2"
                        )
        );
        assertEquals(
                before
                        .digest(
                                "spring-boot",
                                "4.1.2"
                        ),
                store
                        .digest(
                                "spring-boot",
                                "4.1.2"
                        )
        );
        assertEquals(
                store
                        .digest(
                                "spring-boot",
                                "4.1.2"
                        ),
                changedStore
                        .digest(
                                "spring-boot",
                                "4.1.2"
                        )
        );
        assertNotEquals(
                store
                        .digest(
                                "spring-boot",
                                "3.5.16"
                        ),
                changedStore
                        .digest(
                                "spring-boot",
                                "3.5.16"
                        )
        );
        assertNotEquals(
                before
                        .digest(),
                store
                        .digest()
        );
        assertNotEquals(
                store
                        .digest(
                                "spring-boot",
                                "4.1.2"
                        ),
                store
                        .digest(
                                "spring-boot",
                                "4.0.9"
                        )
        );
    }

    // 정확 버전 고정본이 있고 commit이 같으며 파일 sha256이 source.json 값과 같음
    private boolean pinned(
            String exactVersion,
            String commit
    ) {

        LegalCopy copy = store
                .copy(
                        "spring-boot",
                        exactVersion
                )
                .orElseThrow();

        return copy
                .filesMatch() && commit
                        .equals(copy
                                .commit());
    }

    // 고정본 저장소 하나로 만든 임베딩 꺼짐 처리 설정 hash
    private static String hash(LegalCopyStore legalCopyStore) {

        return new ProcessingConfigService(
                new ParserProfileStore(),
                legalCopyStore,
                new ProcessingConfigPolicy(),
                Optional
                        .empty(),
                16
        )
                .current(
                        DocumentParseService.PARSER_POLICY_VERSION,
                        ChunkService.CHUNKER_POLICY_VERSION
                )
                .hash();
    }
}
