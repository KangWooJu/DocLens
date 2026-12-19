package io.github.kangwooju.doclens.pipeline.parse.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.pipeline.parse.dto.AsciidocRules;
import io.github.kangwooju.doclens.pipeline.parse.dto.ParserProfile;
import io.github.kangwooju.doclens.pipeline.parse.type.ApprovalState;

@DisplayName("기본 등록 파서 프로필")
class ParserProfileStoreTests {

    private static final String RAW = "https://raw.githubusercontent.com/spring-projects/spring-boot/0123456789abcdef0123456789abcdef01234567/";

    private static final String PAGE = "src/docs/antora/modules/reference/pages/web/servlet.adoc";

    private final ParserProfileStore store = new ParserProfileStore();

    @Test
    @DisplayName("3.x 저장소 경로 쪽은 3.x 프로필, 4.x 경로 쪽은 4.x 프로필로 찾음")
    void findsProfileByRepositoryLayout() {

        assertEquals(
                ParserProfileStore.SPRING_BOOT_ASCIIDOC_REFERENCE_3X,
                store
                        .find(
                                "spring-boot",
                                DocumentType.REFERENCE,
                                RAW + "spring-boot-project/spring-boot-docs/" + PAGE
                        )
                        .orElseThrow()
        );
        assertEquals(
                ParserProfileStore.SPRING_BOOT_ASCIIDOC_REFERENCE,
                store
                        .find(
                                "spring-boot",
                                DocumentType.REFERENCE,
                                RAW + "documentation/spring-boot-docs/" + PAGE
                        )
                        .orElseThrow()
        );
    }

    @Test
    @DisplayName("3.x 프로필은 표본 대조 뒤 ENABLED, 표본 10쪽 hash를 갖고 경로 접두 넷 외 규칙은 4.x와 같음")
    void threeXProfileDiffersOnlyInPaths() {

        ParserProfile threeX = ParserProfileStore.SPRING_BOOT_ASCIIDOC_REFERENCE_3X;
        ParserProfile fourX = ParserProfileStore.SPRING_BOOT_ASCIIDOC_REFERENCE;
        AsciidocRules rules = threeX
                .asciidoc();
        AsciidocRules expected = new AsciidocRules(
                fourX
                        .asciidoc()
                        .readerUrlRoot(),
                fourX
                        .asciidoc()
                        .sourceViewRoot(),
                swap(fourX
                        .asciidoc()
                        .antoraModulesPath()),
                swap(fourX
                        .asciidoc()
                        .rootExamplesPath()),
                fourX
                        .asciidoc()
                        .includeCodePaths()
                        .entrySet()
                        .stream()
                        .collect(Collectors
                                .toMap(
                                        Map.Entry::getKey,
                                        entry -> swap(entry
                                                .getValue())
                                )),
                fourX
                        .asciidoc()
                        .generatedIncludes(),
                fourX
                        .asciidoc()
                        .linkAttributePrefixes(),
                fourX
                        .asciidoc()
                        .residueAllowlist(),
                fourX
                        .asciidoc()
                        .attributes(),
                fourX
                        .asciidoc()
                        .exactVersionAttribute(),
                null
        );

        assertEquals(
                ApprovalState.ENABLED,
                threeX
                        .approvalState()
        );
        assertEquals(
                10,
                threeX
                        .fixtureHashes()
                        .size()
        );
        assertEquals(
                swap(fourX
                        .urlPattern()),
                threeX
                        .urlPattern()
        );
        assertEquals(
                expected,
                rules
        );
        assertEquals(
                List
                        .of(
                                fourX
                                        .rootSelector(),
                                fourX
                                        .headingSelectors(),
                                fourX
                                        .tabSelectors(),
                                fourX
                                        .versionMarkerRule(),
                                fourX
                                        .defaultTabRule(),
                                fourX
                                        .preferredDefaultLabels(),
                                fourX
                                        .canonicalLabels(),
                                fourX
                                        .groupTypes()
                        ),
                List
                        .of(
                                threeX
                                        .rootSelector(),
                                threeX
                                        .headingSelectors(),
                                threeX
                                        .tabSelectors(),
                                threeX
                                        .versionMarkerRule(),
                                threeX
                                        .defaultTabRule(),
                                threeX
                                        .preferredDefaultLabels(),
                                threeX
                                        .canonicalLabels(),
                                threeX
                                        .groupTypes()
                        )
        );
    }

    @Test
    @DisplayName("Framework 쪽은 project spring-framework와 framework-docs ROOT 경로로만 Framework 프로필을 찾음")
    void findsFrameworkProfileByProjectAndPath() {

        String page = "https://raw.githubusercontent.com/spring-projects/spring-framework/0123456789abcdef0123456789abcdef01234567/framework-docs/modules/ROOT/pages/core/aop-api/pointcuts.adoc";

        assertEquals(
                ParserProfileStore.SPRING_FRAMEWORK_ASCIIDOC_REFERENCE,
                store
                        .find(
                                "spring-framework",
                                DocumentType.REFERENCE,
                                page
                        )
                        .orElseThrow()
        );
        assertTrue(store
                .find(
                        "spring-boot",
                        DocumentType.REFERENCE,
                        page
                )
                .isEmpty());
        assertTrue(store
                .find(
                        "spring-framework",
                        DocumentType.REFERENCE,
                        RAW + "documentation/spring-boot-docs/" + PAGE
                )
                .isEmpty());
    }

    @Test
    @DisplayName("Framework 프로필은 표본 대조 뒤 ENABLED, 표본 11쪽 hash, XML 예시 뿌리와 Xml 탭을 언어 탭으로 둠")
    void frameworkProfileAddsXmlLanguage() {

        ParserProfile framework = ParserProfileStore.SPRING_FRAMEWORK_ASCIIDOC_REFERENCE;

        assertEquals(
                ApprovalState.ENABLED,
                framework
                        .approvalState()
        );
        assertEquals(
                11,
                Set
                        .copyOf(framework
                                .fixtureHashes())
                        .size()
        );
        assertEquals(
                Set
                        .of(
                                "java",
                                "kotlin",
                                "xml"
                        ),
                framework
                        .asciidoc()
                        .includeCodePaths()
                        .keySet()
        );
        assertEquals(
                "framework-docs/src/main/resources/org/springframework/docs/",
                framework
                        .asciidoc()
                        .includeCodePaths()
                        .get("xml")
        );
        assertEquals(
                "xml",
                framework
                        .canonicalLabels()
                        .get("Xml")
        );
        assertTrue(framework
                .groupTypes()
                .get(VariantGroupType.LANGUAGE)
                .contains("xml"));
    }

    @Test
    @DisplayName("5.3 장 파일은 5.x 프로필, 하위 폴더 파일은 프로필 없음, 5.x 프로필은 전체 쪽 대조 뒤 ENABLED")
    void findsFrameworkChapterProfile() {

        String docs = "https://raw.githubusercontent.com/spring-projects/spring-framework/0123456789abcdef0123456789abcdef01234567/src/docs/asciidoc/";
        ParserProfile chapter = store
                .find(
                        "spring-framework",
                        DocumentType.REFERENCE,
                        docs + "core.adoc"
                )
                .orElseThrow();

        assertEquals(
                ParserProfileStore.SPRING_FRAMEWORK_ASCIIDOC_REFERENCE_5X,
                chapter
        );
        assertEquals(
                ApprovalState.ENABLED,
                chapter
                        .approvalState()
        );
        assertEquals(
                "src/docs/asciidoc/",
                chapter
                        .asciidoc()
                        .documentPath()
        );
        assertTrue(store
                .find(
                        "spring-framework",
                        DocumentType.REFERENCE,
                        docs + "core/core-beans.adoc"
                )
                .isEmpty());
    }

    @Test
    @DisplayName("2.7 장 파일은 2.x 프로필, 하위 폴더 파일은 프로필 없음, 2.x 프로필은 사용자 승인 전이라 CANDIDATE, 예시 경로는 3.x와 같음")
    void findsBoot2ChapterProfile() {

        String docs = RAW + "spring-boot-project/spring-boot-docs/src/docs/asciidoc/";
        ParserProfile chapter = store
                .find(
                        "spring-boot",
                        DocumentType.REFERENCE,
                        docs + "features.adoc"
                )
                .orElseThrow();

        assertEquals(
                ParserProfileStore.SPRING_BOOT_ASCIIDOC_REFERENCE_2X,
                chapter
        );
        assertEquals(
                ApprovalState.CANDIDATE,
                chapter
                        .approvalState()
        );
        assertEquals(
                ParserProfileStore.SPRING_BOOT_ASCIIDOC_REFERENCE_3X
                        .asciidoc()
                        .includeCodePaths(),
                chapter
                        .asciidoc()
                        .includeCodePaths()
        );
        assertTrue(store
                .find(
                        "spring-boot",
                        DocumentType.REFERENCE,
                        docs + "features/logging.adoc"
                )
                .isEmpty());
    }

    // 4.x 문서 경로 접두를 3.x 접두로 바꾼 값
    private static String swap(String value) {

        return value
                .replace(
                        "documentation/spring-boot-docs/",
                        "spring-boot-project/spring-boot-docs/"
                );
    }
}
