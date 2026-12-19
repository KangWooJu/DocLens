package io.github.kangwooju.doclens.pipeline.parse.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.pipeline.pack.BuildFixtures;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.pipeline.parse.dto.Block;
import io.github.kangwooju.doclens.pipeline.parse.dto.BlockLink;
import io.github.kangwooju.doclens.pipeline.parse.dto.ResolvedInclude;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;
import io.github.kangwooju.doclens.pipeline.parse.dto.StructuredDocument;
import io.github.kangwooju.doclens.pipeline.parse.dto.StructuredSection;
import io.github.kangwooju.doclens.pipeline.parse.dto.TabGroup;
import io.github.kangwooju.doclens.pipeline.parse.dto.TabVariant;
import io.github.kangwooju.doclens.pipeline.parse.exception.DocumentHoldException;
import io.github.kangwooju.doclens.pipeline.parse.store.ParserProfileStore;
import io.github.kangwooju.doclens.pipeline.parse.type.ApprovalState;
import io.github.kangwooju.doclens.pipeline.parse.type.BlockKind;
import io.github.kangwooju.doclens.pipeline.parse.type.HoldReason;

@DisplayName("일반 Asciidoctor 모드 원본의 구조 산출물 변환")
class PlainAsciidocParseTests {

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private static final String RAW = "https://raw.githubusercontent.com/spring-projects/spring-framework/" + COMMIT + "/";

    private static final String DOCS = "src/docs/asciidoc/";

    private static final String VIEW = "https://github.com/spring-projects/spring-framework/blob/" + COMMIT + "/" + DOCS;

    private static final String READER = "https://docs.spring.io/spring-framework/docs/5.3.39/reference/html/";

    private static final DocumentParseService SERVICE = ParseFixtures
            .service(ParseFixtures
                    .withApproval(
                            ParserProfileStore.SPRING_FRAMEWORK_ASCIIDOC_REFERENCE_5X,
                            ApprovalState.ENABLED
                    ));

    // include 두 단계와 id 없는 제목이 든 장
    private static final Map<String, String> CHAPTER = Map
            .of(
                    "web.adoc",
                    """
                            [[spring-web]]
                            = Web on Servlet Stack
                            :toc: left

                            Intro, see <<web.adoc#mvc>>, <<web/webmvc-functional.adoc#webmvc-fn,functional>>,
                            <<spring-web>> and <<core.adoc#beans,the container>>.

                            include::web/webmvc.adoc[leveloffset=+1]

                            == Final by Default
                            Last {spring-version} text.
                            """,
                    "web/webmvc.adoc",
                    """
                            [[mvc]]
                            = Spring Web MVC

                            See {api-spring-framework}/web/Dispatcher.html[`Dispatcher`].

                            include::webmvc-functional.adoc[leveloffset=+1]
                            """,
                    "web/webmvc-functional.adoc",
                    """
                            // 첫 줄
                            [[webmvc-fn]]
                            = Functional Endpoints
                            Nested {doc-root}/a.html[body].
                            """
            );

    @Test
    @DisplayName("상대 include는 그 줄이 든 파일 폴더 기준으로 풀리고 leveloffset만큼 아래 섹션, 사용한 include의 주소와 hash가 남음")
    void resolvesNestedRelativeIncludes() {

        StructuredDocument document = parse(
                "web.adoc",
                CHAPTER
        );

        assertEquals(
                List
                        .of(
                                "1 Web on Servlet Stack",
                                "2 Spring Web MVC",
                                "3 Functional Endpoints",
                                "2 Final by Default"
                        ),
                document
                        .sections()
                        .stream()
                        .map(section -> section
                                .level() + " " + section
                                        .headingPath()
                                        .getLast())
                        .toList()
        );
        assertEquals(
                "Nested body.",
                text(
                        document,
                        "webmvc-fn"
                )
        );
        assertEquals(
                "See Dispatcher.",
                text(
                        document,
                        "mvc"
                )
        );
        assertEquals(
                "Last 5.3.39 text.",
                text(
                        document,
                        "final-by-default"
                )
        );
        assertEquals(
                List
                        .of(
                                include("web/webmvc.adoc"),
                                include("web/webmvc-functional.adoc")
                        ),
                document
                        .provenance()
                        .includes()
        );
    }

    @Test
    @DisplayName("섹션 인용의 읽기 주소는 장 쪽과 id, 원본 주소는 제목이 든 파일과 제목 줄, 쪽 제목은 문서 id")
    void citesChapterAndSourceFile() {

        StructuredDocument document = parse(
                "web.adoc",
                CHAPTER
        );

        assertEquals(
                List
                        .of(
                                READER + "web.html#spring-web " + VIEW + "web.adoc?plain=1#L2",
                                READER + "web.html#mvc " + VIEW + "web/webmvc.adoc?plain=1#L2",
                                READER + "web.html#webmvc-fn " + VIEW + "web/webmvc-functional.adoc?plain=1#L3",
                                READER + "web.html#final-by-default " + VIEW + "web.adoc?plain=1#L10"
                        ),
                document
                        .sections()
                        .stream()
                        .map(section -> section
                                .citation()
                                .readerUrl() + " " + section
                                        .citation()
                                        .sourceUrl())
                        .toList()
        );
    }

    @Test
    @DisplayName("id 없는 쪽 제목은 앵커 없는 읽기 주소")
    void citesPageWithoutId() {

        StructuredSection title = page("= Title\n\nbody\n")
                .sections()
                .getFirst();

        assertNull(title
                .anchor());
        assertEquals(
                READER + "t.html",
                title
                        .citation()
                        .readerUrl()
        );
    }

    @Test
    @DisplayName("자기 쪽과 합쳐진 파일 참조는 쪽 안 링크, 다른 쪽 참조는 그 쪽 주소, 자동 목차는 글로 나오지 않음")
    void resolvesReferencesWithoutToc() {

        Block intro = parse(
                "web.adoc",
                CHAPTER
        )
                .sections()
                .getFirst()
                .blocks()
                .getFirst();

        assertEquals(
                "Intro, see Spring Web MVC, functional, Web on Servlet Stack and the container.",
                intro
                        .text()
        );
        assertEquals(
                List
                        .of(
                                "#mvc",
                                "#webmvc-fn",
                                "#spring-web",
                                "core.adoc#beans"
                        ),
                intro
                        .links()
                        .stream()
                        .map(BlockLink::href)
                        .toList()
        );
    }

    @Test
    @DisplayName("문서 폴더 밖 include, 없는 include, 쪽 안에 없는 id 참조, 섹션 id를 끈 쪽은 ASCIIDOC_UNRESOLVED")
    void holdsUnresolved() {

        Map<String, String> files = Map
                .of(
                        "../outside.adoc",
                        "outside\n"
                );

        assertUnresolved(
                "include ../outside.adoc not found",
                "include::../outside.adoc[]",
                files
        );
        assertUnresolved(
                "include missing.adoc not found",
                "include::missing.adoc[]",
                files
        );
        assertUnresolved(
                "reference without target #nope",
                "see <<nope>>",
                files
        );
        assertUnresolved(
                "no source location for section",
                ":!sectids:\n\n== No Id\n\nbody",
                files
        );
    }

    @Test
    @DisplayName("엔진이 준 줄이 제목 줄이 아니거나 태그로 거른 include면 틀린 줄을 인용하지 않고 ASCIIDOC_UNRESOLVED")
    void holdsMislocatedTitles() {

        Map<String, String> files = Map
                .of(
                        "i.adoc",
                        "included\n",
                        "last.adoc",
                        "text\n\n== Last",
                        "tagged.adoc",
                        "== A\n\na\n\n// tag::b[]\n== B\n\nb\n// end::b[]\n"
                );

        for (String body : List
                .of(
                        "== A\ninclude::i.adoc[]",
                        "== A\ninclude::i.adoc[leveloffset=+1]",
                        "== A\nifdef::reproducible[]\nx\nendif::[]",
                        "include::last.adoc[]\nafter"
                )) {
            assertUnresolved(
                    "no section title at ",
                    body,
                    files
            );
        }

        assertUnresolved(
                "include tagged.adoc has tags",
                "include::tagged.adoc[tag=b]",
                files
        );
    }

    @Test
    @DisplayName("책 형식의 part 제목은 쪽 제목 줄이 아니라 자기 제목 줄을 인용")
    void citesPartTitle() {

        StructuredDocument document = page("[[t]]\n= T\n:doctype: book\n\nintro\n\n[[two]]\n= Part Two\n\n== A\n\nbody\n");

        assertEquals(
                VIEW + "t.adoc?plain=1#L8",
                section(
                        document,
                        "two"
                )
                        .citation()
                        .sourceUrl()
        );
    }

    @Test
    @DisplayName("8단계 제목은 윗절 글로 섞이지 않고 ASCIIDOC_UNRESOLVED")
    void holdsEighthLevelSection() {

        assertUnresolved(
                "sections without a supported heading level [g]",
                "== A\n=== B\n==== C\n===== D\n====== E\n\ninclude::deep.adoc[leveloffset=+2]",
                Map
                        .of(
                                "deep.adoc",
                                "===== F\n\n[[g]]\n====== G\n\neighth\n"
                        )
        );
    }

    @Test
    @DisplayName("하위 폴더 파일 주소는 쪽으로 받지 않고, 등록 프로필은 CANDIDATE라 SELECTOR_UNVERIFIED")
    void holdsNestedFileAndCandidate() {

        Map<String, SourceDocument> sources = sources(CHAPTER);

        assertEquals(
                HoldReason.SELECTOR_UNVERIFIED,
                assertThrows(
                        DocumentHoldException.class,
                        () -> parse(
                                "web/webmvc.adoc",
                                CHAPTER
                        )
                )
                        .reason()
        );
        assertEquals(
                List
                        .of("document URL is outside " + DOCS),
                ParseFixtures.ASCIIDOC_HTML_HELPER
                        .html(
                                sources
                                        .get(RAW + DOCS + "web/webmvc.adoc"),
                                ParserProfileStore.SPRING_FRAMEWORK_ASCIIDOC_REFERENCE_5X
                                        .asciidoc(),
                                sources
                        )
                        .unresolved()
        );
        assertEquals(
                HoldReason.SELECTOR_UNVERIFIED,
                assertThrows(
                        DocumentHoldException.class,
                        () -> ParseFixtures
                                .service(ParserProfileStore.SPRING_FRAMEWORK_ASCIIDOC_REFERENCE_5X)
                                .parse(
                                        sources
                                                .get(RAW + DOCS + "web.adoc"),
                                        sources
                                )
                )
                        .reason()
        );
    }

    @Test
    @DisplayName("7단계 제목은 윗절 글이 아니라 자기 섹션")
    void opensSeventhLevelSection() {

        StructuredDocument document = page("""
                = T

                == A
                === B
                ==== C
                ===== D
                ====== E

                include::deep.adoc[leveloffset=+1]
                """,
                Map
                        .of(
                                "deep.adoc",
                                "[[f]]\n====== F\nseventh\n"
                        ));

        assertEquals(
                7,
                section(
                        document,
                        "f"
                )
                        .level()
        );
        assertEquals(
                "seventh",
                text(
                        document,
                        "f"
                )
        );
    }

    @Test
    @DisplayName("primary와 secondary 코드는 언어 탭, 코드 뒤 설명 목록은 그 코드의 패널")
    void groupsSwitchesWithCallouts() {

        for (boolean javaNotes : List
                .of(
                        true,
                        false
                )) {
            for (boolean kotlinNotes : List
                    .of(
                            true,
                            false
                    )) {
                String javaCode = javaNotes ? java("a // <1>") + "<1> java note\n" : java("a");
                String kotlinCode = kotlinNotes ? kotlin("b // <1>") + "<1> kotlin note\n" : kotlin("b");
                List<Block> blocks = page("= T\n\n" + javaCode + "\n" + kotlinCode)
                        .sections()
                        .getFirst()
                        .blocks();
                TabGroup group = blocks
                        .getFirst()
                        .tabGroup();

                assertEquals(
                        1,
                        blocks
                                .size()
                );
                assertEquals(
                        VariantGroupType.LANGUAGE,
                        group
                                .groupType()
                );
                assertEquals(
                        List
                                .of(
                                        "Java:a" + (javaNotes ? " // (1)|1. java note" : ""),
                                        "Kotlin:b" + (kotlinNotes ? " // (1)|1. kotlin note" : "")
                                ),
                        variants(group)
                );
            }
        }
    }

    @Test
    @DisplayName("마지막 탭 뒤에만 있는 설명은 첫 코드에 번호가 있으면 탭 밖, 없으면 마지막 탭 안")
    void placesTrailingCallouts() {

        List<Block> shared = page("= T\n\n" + java("a // <1>") + "\n" + kotlin("b // <1>") + "<1> shared note\n")
                .sections()
                .getFirst()
                .blocks();
        List<Block> kotlinOnly = page("= T\n\n" + java("a") + "\n" + kotlin("b // <1>") + "<1> kotlin note\n")
                .sections()
                .getFirst()
                .blocks();

        assertEquals(
                List
                        .of(
                                "Java:a // (1)",
                                "Kotlin:b // (1)"
                        ),
                variants(shared
                        .getFirst()
                        .tabGroup())
        );
        assertEquals(
                "1. shared note",
                shared
                        .getLast()
                        .text()
        );
        assertEquals(
                1,
                kotlinOnly
                        .size()
        );
        assertEquals(
                List
                        .of(
                                "Java:a",
                                "Kotlin:b // (1)|1. kotlin note"
                        ),
                variants(kotlinOnly
                        .getFirst()
                        .tabGroup())
        );
    }

    @Test
    @DisplayName("짝 없는 primary와 제목 없는 secondary는 일반 코드 블록")
    void keepsLoneCodeBlocks() {

        List<Block> blocks = page("= T\n\n" + java("a") + "\ntext\n\n" + java("b") + "\n[source,kotlin,role=\"secondary\"]\n----\nc\n----\n")
                .sections()
                .getFirst()
                .blocks();

        assertEquals(
                List
                        .of(
                                BlockKind.CODE,
                                BlockKind.PARAGRAPH,
                                BlockKind.CODE,
                                BlockKind.CODE
                        ),
                blocks
                        .stream()
                        .map(Block::kind)
                        .toList()
        );
        assertEquals(
                "Java",
                blocks
                        .getFirst()
                        .title()
        );
    }

    @Test
    @DisplayName("블록이 든 바깥 목록은 항목 글 문단, 블록, 이어지는 문단, 탭을 원문 순서대로 풂")
    void flattensListWithBlocks() {

        List<Block> blocks = page("= T\n\n* one\n+\n....\nliteral\n....\n+\nmore\n* two\n* three\n+\n" + java("a") + "+\n" + kotlin("b"))
                .sections()
                .getFirst()
                .blocks();

        assertEquals(
                List
                        .of(
                                "PARAGRAPH - one",
                                "CODE literal",
                                "PARAGRAPH more",
                                "PARAGRAPH - two",
                                "PARAGRAPH - three",
                                "TAB_GROUP null"
                        ),
                blocks
                        .stream()
                        .map(block -> block
                                .kind() + " " + block
                                        .text())
                        .toList()
        );
    }

    @Test
    @DisplayName("블록 32개를 넘는 목록도 항목 글과 그 코드가 같은 청크")
    void keepsItemTextWithCode() {

        int items = 40;
        List<String> chunks = BuildFixtures
                .chunkService()
                .chunk(page("= T\n\n" + IntStream
                        .range(
                                0,
                                items
                        )
                        .mapToObj(index -> "* item" + index + "\n+\n----\ncode" + index + "\n----\n")
                        .collect(Collectors
                                .joining("\n"))))
                .sections()
                .stream()
                .flatMap(section -> section
                        .chunks()
                        .stream())
                .map(PackChunk::content)
                .toList();

        assertTrue(chunks
                .size() > 1);

        for (int index = 0; index < items; index++) {
            String expected = "- item" + index + "\n\n```\ncode" + index + "\n```";

            assertTrue(
                    chunks
                            .stream()
                            .anyMatch(chunk -> chunk
                                    .contains(expected)),
                    expected
            );
        }
    }

    @Test
    @DisplayName("안쪽 목록이나 제목이 있는 목록, 블록이 든 ol, 다음 번호가 남은 callout 목록은 BLOCK_IN_LIST")
    void holdsAmbiguousLists() {

        String code = "+\n----\ncode\n----\n";

        for (String body : List
                .of(
                        "* one\n** inner\n" + code + "* two\n" + code,
                        "* one\n** inner\n* two\n" + code,
                        ".Title\n* one\n" + code,
                        ". one\n" + code,
                        ". one\n* inner\n" + code,
                        "----\nx <1>\ny <2>\nz <3>\n----\n<1> first\n" + code + "<2> second\n<3> third\n",
                        "----\nx <1>\ny <2>\nz <3>\n----\n<1> first\n<2> second\n" + code + "<3> third\n",
                        "----\nx <1>\ny <2>\n----\n<1> first\n+\n----\nextra <1>\n----\n<2> second\n"
                )) {
            DocumentHoldException held = assertThrows(
                    DocumentHoldException.class,
                    () -> page("= T\n\n" + body)
            );

            assertEquals(
                    HoldReason.BLOCK_NESTING_UNSUPPORTED,
                    held
                            .reason(),
                    body
            );
            assertTrue(held
                    .getMessage()
                    .contains("BLOCK_IN_LIST"));
        }
    }

    @Test
    @DisplayName("마지막 callout 항목의 블록은 번호를 바꾸지 않고 목록 뒤로")
    void movesBlockAfterLastCallout() {

        List<Block> blocks = page("= T\n\n----\nx <1>\ny <2>\n----\n<1> first\n<2> second\n+\n----\nextra\n----\n")
                .sections()
                .getFirst()
                .blocks();

        assertEquals(
                List
                        .of(
                                "x (1)\ny (2)",
                                "1. first\n2. second",
                                "extra"
                        ),
                blocks
                        .stream()
                        .map(Block::text)
                        .toList()
        );
    }

    @Test
    @DisplayName("허용한 경고는 쪽과 건수가 같을 때만 통과하고 다시 시작한 설명 번호는 1번, 건수가 다르거나 다른 쪽이면 보류")
    void allowsWarningsByCount() {

        List<Block> blocks = parse(
                "testing.adoc",
                Map
                        .of(
                                "testing.adoc",
                                dirtiesContext(6)
                        )
        )
                .sections()
                .getFirst()
                .blocks();

        assertEquals(
                12,
                blocks
                        .size()
        );
        assertEquals(
                "- item5",
                blocks
                        .get(10)
                        .text()
        );
        assertEquals(
                List
                        .of(
                                "Java:a // (1)|1. note",
                                "Kotlin:b // (1)|1. note"
                        ),
                variants(blocks
                        .get(11)
                        .tabGroup())
        );

        for (int count : List
                .of(
                        5,
                        7
                )) {
            assertEquals(
                    HoldReason.ASCIIDOC_UNRESOLVED,
                    hold(
                            "testing.adoc",
                            dirtiesContext(count),
                            Map
                                    .of()
                    )
            );
        }

        assertEquals(
                HoldReason.ASCIIDOC_UNRESOLVED,
                hold(
                        "t.adoc",
                        dirtiesContext(6),
                        Map
                                .of()
                )
        );
    }

    // 항목마다 Java, Kotlin 탭과 각각의 1번 설명이 든 목록, 둘째 설명은 첫 callout 목록의 2번으로 읽힘
    private static String dirtiesContext(int items) {

        return "= T\n\n" + IntStream
                .range(
                        0,
                        items
                )
                .mapToObj(index -> "* item" + index + "\n+\n" + java("a // <1>") + "<1> note\n+\n" + kotlin("b // <1>") + "<1> note\n")
                .collect(Collectors
                        .joining("\n"));
    }

    // 제목이 Java인 primary 코드 블록
    private static String java(String code) {

        return "[source,java,role=\"primary\"]\n.Java\n----\n" + code + "\n----\n";
    }

    // 제목이 Kotlin인 secondary 코드 블록
    private static String kotlin(String code) {

        return "[source,kotlin,role=\"secondary\"]\n.Kotlin\n----\n" + code + "\n----\n";
    }

    // 변형마다 라벨과 블록 글
    private static List<String> variants(TabGroup group) {

        return group
                .variants()
                .stream()
                .map(PlainAsciidocParseTests::variant)
                .toList();
    }

    // 변형 하나의 라벨과 | 로 이은 블록 글
    private static String variant(TabVariant variant) {

        return variant
                .label() + ":" + variant
                        .blocks()
                        .stream()
                        .map(Block::text)
                        .collect(Collectors
                                .joining("|"));
    }

    // CHAPTER include 하나의 기대 사용 기록
    private static ResolvedInclude include(String path) {

        return new ResolvedInclude(
                RAW + DOCS + path,
                sha256(CHAPTER
                        .get(path)
                        .getBytes(StandardCharsets.UTF_8)),
                null
        );
    }

    // anchor가 같은 섹션의 첫 블록 글
    private static String text(
            StructuredDocument document,
            String anchor
    ) {

        return section(
                document,
                anchor
        )
                .blocks()
                .getFirst()
                .text();
    }

    // anchor가 같은 섹션
    private static StructuredSection section(
            StructuredDocument document,
            String anchor
    ) {

        return document
                .sections()
                .stream()
                .filter(section -> anchor
                        .equals(section
                                .anchor()))
                .findFirst()
                .orElseThrow();
    }

    // include 없는 쪽 하나의 파싱
    private static StructuredDocument page(String text) {

        return page(
                text,
                Map
                        .of()
        );
    }

    // include가 있는 쪽 하나의 파싱
    private static StructuredDocument page(
            String text,
            Map<String, String> includes
    ) {

        Map<String, String> files = new TreeMap<>(includes);
        files
                .put(
                        "t.adoc",
                        text
                );

        return parse(
                "t.adoc",
                files
        );
    }

    // 사유에 message가 든 ASCIIDOC_UNRESOLVED 보류
    private static void assertUnresolved(
            String message,
            String body,
            Map<String, String> includes
    ) {

        DocumentHoldException held = assertThrows(
                DocumentHoldException.class,
                () -> page(
                        "[[t]]\n= T\n\n" + body + "\n",
                        includes
                ),
                body
        );

        assertEquals(
                HoldReason.ASCIIDOC_UNRESOLVED,
                held
                        .reason(),
                body
        );
        assertTrue(
                held
                        .getMessage()
                        .contains(message),
                held
                        .getMessage()
        );
    }

    // 쪽 하나를 파싱할 때의 보류 이유
    private static HoldReason hold(
            String page,
            String text,
            Map<String, String> includes
    ) {

        Map<String, String> files = new TreeMap<>(includes);
        files
                .put(
                        page,
                        text
                );

        return assertThrows(
                DocumentHoldException.class,
                () -> parse(
                        page,
                        files
                )
        )
                .reason();
    }

    // 문서 폴더 기준 경로와 글로 준 파일 중 쪽 하나의 파싱
    private static StructuredDocument parse(
            String page,
            Map<String, String> files
    ) {

        Map<String, SourceDocument> sources = sources(files);

        return SERVICE
                .parse(
                        sources
                                .get(RAW + DOCS + page),
                        sources
                );
    }

    // 파일마다 5.3.39 원본, key는 commit 고정 원본 URL
    private static Map<String, SourceDocument> sources(Map<String, String> files) {

        return files
                .entrySet()
                .stream()
                .map(file -> source(
                        file
                                .getKey(),
                        file
                                .getValue()
                ))
                .collect(Collectors
                        .toMap(
                                SourceDocument::canonicalUrl,
                                source -> source
                        ));
    }

    // 문서 폴더 기준 경로 하나의 원본, ../ 경로는 문서 폴더 밖 파일
    private static SourceDocument source(
            String path,
            String text
    ) {

        String url = RAW + (path
                .startsWith("../") ? "src/docs/" + path
                        .substring("../"
                                .length()) : DOCS + path);
        byte[] bytes = text
                .getBytes(StandardCharsets.UTF_8);

        return new SourceDocument(
                sha256(url
                        .getBytes(StandardCharsets.UTF_8)),
                "spring-framework",
                "5.3.39",
                DocumentType.REFERENCE,
                url,
                url,
                url,
                "sha256:" + "5"
                        .repeat(64),
                sha256(bytes),
                bytes
        );
    }

    // 바이트의 sha256: 접두 hex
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
