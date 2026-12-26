package io.github.kangwooju.doclens.mcp.search.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.dto.CodeVariant;
import io.github.kangwooju.doclens.core.pack.dto.PackSection;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.mcp.global.response.exception.ToolFailureException;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.SectionPacks;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkResult;
import io.github.kangwooju.doclens.mcp.search.dto.SearchPage;
import io.github.kangwooju.doclens.mcp.search.dto.SearchRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SectionChunk;
import io.github.kangwooju.doclens.mcp.search.dto.SectionRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SectionResult;
import io.github.kangwooju.doclens.mcp.search.service.SearchService;

@DisplayName("문서 절 트리 조회 Facade")
class SearchFacadeSectionTests {

    private static final String KOTLIN_ONLY = "KOTLIN_ONLY_DSL";

    @TempDir
    Path cacheRoot;

    // 절 트리 문서 guide와 다른 문서 other 설치
    @BeforeEach
    void installTree() {

        PackSection guide = SectionPacks
                .section(
                        "guide",
                        null,
                        0,
                        List
                                .of(SectionPacks
                                        .chunk(
                                                "guide",
                                                0,
                                                "Guide intro"
                                        ))
                );
        PackSection install = SectionPacks
                .section(
                        "install",
                        "guide",
                        1,
                        List
                                .of(
                                        SectionPacks
                                                .chunk(
                                                        "install",
                                                        0,
                                                        "Install steps"
                                                ),
                                        SectionPacks
                                                .chunk(
                                                        "install",
                                                        1,
                                                        "Afterwards"
                                                )
                                )
                );
        PackSection gradle = SectionPacks
                .section(
                        "gradle",
                        "install",
                        2,
                        List
                                .of(SectionPacks
                                        .chunk(
                                                "gradle",
                                                0,
                                                "Gradle setup\n\nplugins { id 'java' }",
                                                List
                                                        .of(
                                                                variant(
                                                                        "groovy",
                                                                        0,
                                                                        true,
                                                                        "plugins { id 'java' }"
                                                                ),
                                                                variant(
                                                                        "kotlin",
                                                                        1,
                                                                        false,
                                                                        KOTLIN_ONLY
                                                                )
                                                        )
                                        ))
                );
        PackSection maven = SectionPacks
                .section(
                        "maven",
                        "install",
                        3,
                        List
                                .of(
                                        SectionPacks
                                                .chunk(
                                                        "maven",
                                                        0,
                                                        "Maven first part"
                                                ),
                                        SectionPacks
                                                .chunk(
                                                        "maven",
                                                        1,
                                                        "Maven second part"
                                                )
                                )
                );
        PackSection run = SectionPacks
                .section(
                        "run",
                        "guide",
                        4,
                        List
                                .of()
                );
        PackSection runLocal = SectionPacks
                .section(
                        "run-local",
                        "run",
                        5,
                        List
                                .of(SectionPacks
                                        .chunk(
                                                "run-local",
                                                0,
                                                "Run locally with bootRun"
                                        ))
                );
        PackSection other = SectionPacks
                .section(
                        "other",
                        null,
                        0,
                        List
                                .of(SectionPacks
                                        .chunk(
                                                "other",
                                                0,
                                                "Other document"
                                        ))
                );

        SectionPacks
                .install(
                        cacheRoot,
                        List
                                .of(
                                        SectionPacks
                                                .document(
                                                        "guide",
                                                        List
                                                                .of(
                                                                        guide,
                                                                        install,
                                                                        gradle,
                                                                        maven,
                                                                        run,
                                                                        runLocal
                                                                )
                                                ),
                                        SectionPacks
                                                .document(
                                                        "other",
                                                        List
                                                                .of(other)
                                                )
                                )
                );
    }

    @Test
    @DisplayName("요청 절과 하위 절 전체의 절 ordinal 순서, 절마다 청크 ordinal 순서, 다른 문서 제외")
    void collectsSubtreeInOrdinalOrder() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            List<SectionResult> whole = sections(
                    search,
                    "guide",
                    null
            );

            assertEquals(
                    List
                            .of(
                                    0,
                                    1,
                                    2,
                                    3,
                                    4,
                                    5
                            ),
                    ordinals(whole)
            );
            assertEquals(
                    List
                            .of(
                                    "install",
                                    "gradle",
                                    "maven"
                            )
                            .stream()
                            .map(SectionPacks::sectionId)
                            .toList(),
                    sections(
                            search,
                            "install",
                            null
                    )
                            .stream()
                            .map(SectionResult::id)
                            .toList()
            );

            SectionResult maven = whole
                    .get(3);

            assertEquals(
                    List
                            .of(
                                    "Maven first part",
                                    "Maven second part"
                            ),
                    maven
                            .chunks()
                            .stream()
                            .map(SectionChunk::text)
                            .toList()
            );
            assertEquals(
                    List
                            .of(
                                    "block-maven-0",
                                    "block-maven-1"
                            ),
                    maven
                            .citation()
                            .blockIds()
            );
            assertEquals(
                    "SECTION",
                    maven
                            .kind()
            );
            assertEquals(
                    List
                            .of("maven"),
                    maven
                            .citation()
                            .headingPath()
            );
            assertEquals(
                    "maven",
                    maven
                            .citation()
                            .anchor()
            );
            assertTrue(whole
                    .get(4)
                    .chunks()
                    .isEmpty());
        }
    }

    @Test
    @DisplayName("잎 절 검색 결과의 parentSectionId로 부르면 부모 절 트리, 뿌리 절의 parentSectionId는 null")
    void leafResultLeadsToParentTree() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            ChunkResult leaf = search(
                    search,
                    "Gradle"
            );

            assertEquals(
                    SectionPacks
                            .sectionId("gradle"),
                    leaf
                            .attributes()
                            .sectionId()
            );
            assertEquals(
                    SectionPacks
                            .sectionId("install"),
                    leaf
                            .attributes()
                            .parentSectionId()
            );
            assertEquals(
                    List
                            .of(
                                    1,
                                    2,
                                    3
                            ),
                    ordinals(search
                            .searchFacade()
                            .section(request(
                                    leaf
                                            .attributes()
                                            .parentSectionId(),
                                    null
                            ))
                            .sections())
            );

            assertNull(search(
                    search,
                    "intro"
            )
                    .attributes()
                    .parentSectionId());
            assertNull(sections(
                    search,
                    "guide",
                    null
            )
                    .getFirst()
                    .attributes()
                    .parentSectionId());
            assertEquals(
                    SectionPacks
                            .sectionId("run"),
                    sections(
                            search,
                            "guide",
                            null
                    )
                            .getLast()
                            .attributes()
                            .parentSectionId()
            );
        }
    }

    @Test
    @DisplayName("하위 절이 둘 이상 나온 부모의 도입부와 이어지는 순위, 이미 결과에 있거나 하위 절이 하나면 없음")
    void findsIntroOfParentWithSeveralHits() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            SearchPage page = page(
                    search,
                    "gradle maven",
                    5
            );
            ChunkResult intro = page
                    .intros()
                    .getFirst();

            assertEquals(
                    3,
                    page
                            .results()
                            .size()
            );
            assertEquals(
                    1,
                    page
                            .intros()
                            .size()
            );
            assertEquals(
                    "Install steps",
                    intro
                            .text()
            );
            assertEquals(
                    4,
                    intro
                            .attributes()
                            .rank()
            );
            assertEquals(
                    SearchService.PARENT_INTRO,
                    intro
                            .attributes()
                            .retrievalMode()
            );

            // 부모도 질의에 맞지만 topK 밖
            assertEquals(
                    "Install steps",
                    page(
                            search,
                            "gradle java maven part afterwards",
                            3
                    )
                            .intros()
                            .getFirst()
                            .text()
            );

            // 부모 도입부가 이미 결과에 있는 질의, 같은 하위 절의 청크 둘만 나오는 질의
            for (String query : List
                    .of(
                            "gradle maven steps",
                            "maven"
                    )) {
                assertTrue(page(
                        search,
                        query,
                        5
                )
                        .intros()
                        .isEmpty());
            }
        }
    }

    @Test
    @DisplayName("청크 본문 그대로, 기본 변형만 담긴 본문")
    void servesDefaultVariantOnly() {

        // pipeline ChunkService 계약, 청크 본문은 탭 그룹의 기본 변형만 렌더링하고 다른 변형은 code_variants에만 저장
        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            String text = sections(
                    search,
                    "gradle",
                    null
            )
                    .getFirst()
                    .chunks()
                    .getFirst()
                    .text();

            assertTrue(text
                    .contains("plugins { id 'java' }"));
            assertFalse(text
                    .contains(KOTLIN_ONLY));
        }
    }

    @Test
    @DisplayName("fromOrdinal 이상인 절만, 요청 절보다 작거나 하위 트리에 없는 fromOrdinal은 INVALID_INPUT")
    void readsFromOrdinal() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            assertEquals(
                    List
                            .of(3),
                    ordinals(sections(
                            search,
                            "install",
                            3
                    ))
            );
            assertEquals(
                    List
                            .of(
                                    1,
                                    2,
                                    3
                            ),
                    ordinals(sections(
                            search,
                            "install",
                            1
                    ))
            );

            for (int fromOrdinal : new int[] {0, 4, 99}) {
                assertFailure(
                        ToolErrorCode.INVALID_INPUT,
                        search,
                        request(
                                SectionPacks
                                        .sectionId("install"),
                                fromOrdinal
                        )
                );
            }
        }
    }

    @Test
    @DisplayName("없는 sectionId와 없는 버전의 NOT_FOUND")
    void rejectsUnknownSection() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            assertFailure(
                    ToolErrorCode.NOT_FOUND,
                    search,
                    request(
                            SectionPacks
                                    .sectionId("missing"),
                            null
                    )
            );
            assertFailure(
                    ToolErrorCode.NOT_FOUND,
                    search,
                    new SectionRequest(
                            TestPacks.PROJECT,
                            "3.5.0",
                            null,
                            SectionPacks
                                    .sectionId("guide"),
                            null
                    )
            );
        }
    }

    // 키 절의 트리 조회 결과
    private static List<SectionResult> sections(
            SearchFixtures search,
            String key,
            Integer fromOrdinal
    ) {

        return search
                .searchFacade()
                .section(request(
                        SectionPacks
                                .sectionId(key),
                        fromOrdinal
                ))
                .sections();
    }

    // 질의의 첫 검색 결과
    private static ChunkResult search(
            SearchFixtures search,
            String query
    ) {

        return page(
                search,
                query,
                1
        )
                .results()
                .getFirst();
    }

    // 기본 프로젝트와 버전의 검색 응답
    private static SearchPage page(
            SearchFixtures search,
            String query,
            int topK
    ) {

        return search
                .searchFacade()
                .search(new SearchRequest(
                        query,
                        TestPacks.PROJECT,
                        TestPacks.VERSION,
                        null,
                        topK,
                        List
                                .of()
                ));
    }

    // 기본 프로젝트와 버전의 절 조회 요청
    private static SectionRequest request(
            String sectionId,
            Integer fromOrdinal
    ) {

        return new SectionRequest(
                TestPacks.PROJECT,
                TestPacks.VERSION,
                null,
                sectionId,
                fromOrdinal
        );
    }

    // 결과 절의 ordinal 목록
    private static List<Integer> ordinals(List<SectionResult> sections) {

        return sections
                .stream()
                .map(section -> section
                        .attributes()
                        .ordinal())
                .toList();
    }

    // 기본 여부를 지정한 언어 탭 코드 변형
    private static CodeVariant variant(
            String name,
            int ordinal,
            boolean isDefault,
            String code
    ) {

        return new CodeVariant(
                0,
                VariantGroupType.LANGUAGE,
                name,
                ordinal,
                isDefault,
                code,
                "[]"
        );
    }

    // 절 조회 요청의 지정 오류 코드 실패 확인
    private static void assertFailure(
            ToolErrorCode expected,
            SearchFixtures search,
            SectionRequest request
    ) {

        ToolFailureException failure = assertThrows(
                ToolFailureException.class,
                () -> search
                        .searchFacade()
                        .section(request)
        );

        assertEquals(
                expected,
                failure
                        .code()
        );
    }
}
