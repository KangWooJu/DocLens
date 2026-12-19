package io.github.kangwooju.doclens.pipeline.parse.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.pipeline.parse.dto.Block;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;
import io.github.kangwooju.doclens.pipeline.parse.dto.StructuredDocument;
import io.github.kangwooju.doclens.pipeline.parse.dto.StructuredSection;
import io.github.kangwooju.doclens.pipeline.parse.exception.DocumentHoldException;
import io.github.kangwooju.doclens.pipeline.parse.store.ParserProfileStore;
import io.github.kangwooju.doclens.pipeline.parse.type.ApprovalState;
import io.github.kangwooju.doclens.pipeline.parse.type.BlockKind;
import io.github.kangwooju.doclens.pipeline.parse.type.HoldReason;

@DisplayName("Spring Boot 2.7 일반 Asciidoctor 원본의 구조 산출물 변환")
class BootPlainAsciidocParseTests {

    private static final String RAW = "https://raw.githubusercontent.com/spring-projects/spring-boot/0123456789abcdef0123456789abcdef01234567/";

    private static final String MODULE = "spring-boot-project/spring-boot-docs/src/";

    private static final String READER = "https://docs.spring.io/spring-boot/docs/2.7.18/reference/html/web.html";

    private static final String VIEW = "https://github.com/spring-projects/spring-boot/blob/0123456789abcdef0123456789abcdef01234567/spring-boot-project/spring-boot-docs/src/docs/asciidoc/";

    private static final String DOCS = MODULE + "docs/asciidoc/";

    private static final String JAVA = MODULE + "main/java/org/springframework/boot/docs/";

    private static final String KOTLIN = MODULE + "main/kotlin/org/springframework/boot/docs/";

    private static final DocumentParseService SERVICE = ParseFixtures
            .service(ParseFixtures
                    .withApproval(
                            ParserProfileStore.SPRING_BOOT_ASCIIDOC_REFERENCE_2X,
                            ApprovalState.ENABLED
                    ));

    // 2.7 attributes.adoc에서 결과를 바꿀 수 있는 줄
    private static final String ATTRIBUTES = """
            :toc: left
            :numbered:
            :sectnums:
            :spring-boot-version: current
            :github-tag: main
            :docs-java: {docdir}/../main/java/org/springframework/boot/docs
            :docs-resources: ../../main/resources
            :spring-boot-docs: https://docs.spring.io/spring-boot/docs/{spring-boot-version}
            """;

    // 한 언어만 있는 예시와 태그가 든 예시
    private static final Map<String, String> EXAMPLES = Map
            .of(
                    JAVA + "web/myapp/MyApp.java",
                    "// tag::a[]\nclass MyApp {}\n// end::a[]\nclass Other {}\n",
                    KOTLIN + "web/myapp/MyApp.kt",
                    "// tag::a[]\nclass MyKotlinApp\n// end::a[]\nclass Other\n",
                    JAVA + "web/myapp/Only.java",
                    "class Only {}\n"
            );

    @Test
    @DisplayName("include::code 줄은 절 id 폴더의 Java, Kotlin 예시 탭, 앞 문단에 바로 붙어도 문단과 나뉨, 한 언어면 일반 코드")
    void includesExamplesBySectionId() {

        List<Block> blocks = section(
                parse(
                        """
                                [[web]]
                                = Web
                                include::attributes.adoc[]

                                include::web/my-app.adoc[]
                                """,
                        files(
                                EXAMPLES,
                                DOCS + "web/my-app.adoc",
                                """
                                        [[web.my-app]]
                                        == My App
                                        Send a request:
                                        include::code:MyApp[tag=a]

                                        include::code:Only[]
                                        """
                        )
                ),
                "web.my-app"
        )
                .blocks();

        assertEquals(
                List
                        .of(
                                BlockKind.PARAGRAPH,
                                BlockKind.TAB_GROUP,
                                BlockKind.CODE
                        ),
                blocks
                        .stream()
                        .map(Block::kind)
                        .toList()
        );
        assertEquals(
                "Send a request:",
                blocks
                        .getFirst()
                        .text()
        );
        assertEquals(
                VariantGroupType.LANGUAGE,
                blocks
                        .get(1)
                        .tabGroup()
                        .groupType()
        );
        assertEquals(
                List
                        .of(
                                "Java class MyApp {}",
                                "Kotlin class MyKotlinApp"
                        ),
                variants(blocks
                        .get(1))
        );
        assertEquals(
                "class Only {}",
                blocks
                        .getLast()
                        .text()
                        .strip()
        );
    }

    @Test
    @DisplayName("예시 줄 다음 절도 원본의 줄 번호와 2.7.18 장의 읽기 주소를 인용")
    void citesSectionsAfterExamples() {

        StructuredDocument document = parse(
                """
                        [[web]]
                        = Web
                        include::attributes.adoc[]

                        include::web/my-app.adoc[]

                        [[web.last]]
                        == Last
                        body
                        """,
                files(
                        EXAMPLES,
                        DOCS + "web/my-app.adoc",
                        """
                                [[web.my-app]]
                                == My App
                                Send a request:

                                include::code:MyApp[]

                                [[web.my-app.next]]
                                === Next
                                body
                                """
                )
        );

        assertEquals(
                List
                        .of(
                                READER + "#web.my-app " + VIEW + "web/my-app.adoc?plain=1#L2",
                                READER + "#web.my-app.next " + VIEW + "web/my-app.adoc?plain=1#L8",
                                READER + "#web.last " + VIEW + "web.adoc?plain=1#L8"
                        ),
                Stream
                        .of(
                                "web.my-app",
                                "web.my-app.next",
                                "web.last"
                        )
                        .map(anchor -> section(
                                document,
                                anchor
                        )
                                .citation())
                        .map(citation -> citation
                                .readerUrl() + " " + citation
                                .sourceUrl())
                        .toList()
        );
    }

    @Test
    @DisplayName("예시가 없는 include::code 줄과 코드 블록 안 include::code 줄은 ASCIIDOC_UNRESOLVED")
    void holdsUnresolvedExamples() {

        assertUnresolved(
                "Missing",
                "include::code:Missing[]"
        );
        assertUnresolved(
                "include::code: lines 1, macros 0",
                "----\ninclude::code:Only[]\n----"
        );
    }

    @Test
    @DisplayName("문서 안 속성 줄이 정확한 버전과 제목 번호를 바꾸지 못하고, 링크 속성은 글만 남음")
    void keepsBuildAttributes() {

        StructuredDocument document = parse(
                """
                        [[web]]
                        = Web
                        include::attributes.adoc[]

                        [[web.version]]
                        == Version
                        Boot {spring-boot-version}, see {spring-boot-docs}/api[the API].
                        """,
                Map
                        .of()
        );

        assertEquals(
                List
                        .of(
                                "Web",
                                "Version"
                        ),
                section(
                        document,
                        "web.version"
                )
                        .headingPath()
        );
        assertEquals(
                "Boot 2.7.18, see the API.",
                section(
                        document,
                        "web.version"
                )
                        .blocks()
                        .getFirst()
                        .text()
        );
    }

    @Test
    @DisplayName("코드 안에 남은 링크 속성 표지는 원문에 없는 주소라 ASCIIDOC_UNRESOLVED")
    void holdsLinkAttributeInCode() {

        assertUnresolved(
                "link attribute outside a link",
                "[subs=\"verbatim,attributes\"]\n----\ncurl {spring-boot-docs}/x\n----"
        );
    }

    @Test
    @DisplayName("문서 폴더 옆 main/ 경로는 하위 폴더 파일에서도 예시 뿌리의 파일, 문서 폴더 밖 다른 경로는 ASCIIDOC_UNRESOLVED")
    void includesMainFiles() {

        Map<String, String> files = files(
                Map
                        .of(
                                MODULE + "main/resources/graphql/schema.graphqls",
                                "type Query {}\n",
                                MODULE + "main/r",
                                "short path\n"
                        ),
                DOCS + "web/graphql.adoc",
                "----\ninclude::{docs-resources}/graphql/schema.graphqls[]\n----\n\n----\ninclude::../../main/r[]\n----\n"
        );

        assertEquals(
                List
                        .of(
                                "type Query {}",
                                "short path"
                        ),
                parse(
                        "[[web]]\n= Web\ninclude::attributes.adoc[]\n\ninclude::web/graphql.adoc[]\n",
                        files
                )
                        .sections()
                        .getFirst()
                        .blocks()
                        .stream()
                        .map(Block::text)
                        .map(String::strip)
                        .toList()
        );
        assertUnresolved(
                "include ../other/r not found",
                "include::../other/r[]"
        );
    }

    @Test
    @DisplayName("저장소에 없는 예시 실행 결과와 starter 표는 생성 글 표지 한 줄")
    void marksGeneratedText() {

        assertEquals(
                List
                        .of(
                                "[DocLens] generated content not in source: `example-output/spring-application.txt`",
                                "[DocLens] generated content not in source: starters/application-starters.adoc"
                        ),
                parse(
                        "[[web]]\n= Web\n\n----\ninclude::{spring-application-output}[]\n----\n\ninclude::starters/application-starters.adoc[]\n",
                        Map
                                .of()
                )
                        .sections()
                        .getFirst()
                        .blocks()
                        .stream()
                        .map(Block::text)
                        .map(String::strip)
                        .toList()
        );
    }

    @Test
    @DisplayName("예시 탭과 문서에 직접 쓴 primary, secondary 탭이 한 쪽에 있어도 탭 그룹 id가 다름")
    void numbersTabGroupsAcrossKinds() {

        List<String> ids = parse(
                """
                        [[web.my-app]]
                        = My App

                        include::code:MyApp[]

                        [source,properties,role="primary"]
                        .Properties
                        ----
                        a=b
                        ----

                        [source,yaml,role="secondary"]
                        .Yaml
                        ----
                        a: b
                        ----
                        """,
                EXAMPLES
        )
                .sections()
                .getFirst()
                .blocks()
                .stream()
                .map(block -> block
                        .tabGroup()
                        .elementId())
                .toList();

        assertEquals(
                2,
                ids
                        .stream()
                        .distinct()
                        .count(),
                ids
                        .toString()
        );
    }

    // 사유에 message가 든 ASCIIDOC_UNRESOLVED 보류, 절 id는 web.my-app
    private static void assertUnresolved(
            String message,
            String body
    ) {

        DocumentHoldException held = assertThrows(
                DocumentHoldException.class,
                () -> parse(
                        "[[web.my-app]]\n= My App\n\n" + body + "\n",
                        EXAMPLES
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

    // 탭마다 라벨과 첫 코드 글
    private static List<String> variants(Block block) {

        return block
                .tabGroup()
                .variants()
                .stream()
                .map(variant -> variant
                        .label() + " " + variant
                                .blocks()
                                .getFirst()
                                .text()
                                .strip())
                .toList();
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

    // 파일 목록에 파일 하나를 더한 목록
    private static Map<String, String> files(
            Map<String, String> files,
            String path,
            String text
    ) {

        Map<String, String> all = new TreeMap<>(files);
        all
                .put(
                        path,
                        text
                );

        return all;
    }

    // 저장소 경로와 글로 준 파일에서 web.adoc의 파싱, attributes.adoc는 늘 있음
    private static StructuredDocument parse(
            String text,
            Map<String, String> files
    ) {

        Map<String, SourceDocument> sources = files(
                files(
                        files,
                        DOCS + "attributes.adoc",
                        ATTRIBUTES
                ),
                DOCS + "web.adoc",
                text
        )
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

        return SERVICE
                .parse(
                        sources
                                .get(RAW + DOCS + "web.adoc"),
                        sources
                );
    }

    // 저장소 경로 하나의 2.7.18 원본
    private static SourceDocument source(
            String path,
            String text
    ) {

        String url = RAW + path;

        return new SourceDocument(
                CanonicalJson
                        .sha256(url),
                "spring-boot",
                "2.7.18",
                DocumentType.REFERENCE,
                url,
                url,
                url,
                "sha256:" + "5"
                        .repeat(64),
                CanonicalJson
                        .sha256(text),
                text
                        .getBytes(StandardCharsets.UTF_8)
        );
    }
}
