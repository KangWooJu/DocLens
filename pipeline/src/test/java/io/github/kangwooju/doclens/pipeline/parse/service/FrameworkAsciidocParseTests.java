package io.github.kangwooju.doclens.pipeline.parse.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.pipeline.parse.dto.Block;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;
import io.github.kangwooju.doclens.pipeline.parse.dto.StructuredDocument;
import io.github.kangwooju.doclens.pipeline.parse.dto.StructuredSection;
import io.github.kangwooju.doclens.pipeline.parse.dto.TabGroup;
import io.github.kangwooju.doclens.pipeline.parse.exception.DocumentHoldException;
import io.github.kangwooju.doclens.pipeline.parse.store.ParserProfileStore;
import io.github.kangwooju.doclens.pipeline.parse.type.ApprovalState;
import io.github.kangwooju.doclens.pipeline.parse.type.BlockKind;
import io.github.kangwooju.doclens.pipeline.parse.type.HoldReason;

@DisplayName("Spring Framework AsciiDoc 원본의 구조 산출물 변환")
class FrameworkAsciidocParseTests {

    private static final String RAW = "https://raw.githubusercontent.com/spring-projects/spring-framework/0123456789abcdef0123456789abcdef01234567/";

    private static final String PAGE = "framework-docs/modules/ROOT/pages/core/aop-api/pointcuts.adoc";

    private static final String EXAMPLE = "org/springframework/docs/core/aopapi/aopapipointcutsregex/JdkRegexpConfiguration";

    private static final DocumentParseService SERVICE = ParseFixtures
            .service(ParseFixtures
                    .withApproval(
                            ParserProfileStore.SPRING_FRAMEWORK_ASCIIDOC_REFERENCE,
                            ApprovalState.ENABLED
                    ));

    @Test
    @DisplayName("./ include-code는 쪽 디렉터리 아래 Java, Kotlin, XML 언어 탭, indent=0은 공통 들여쓰기 제거")
    void includesRelativeCodeWithXml() {

        TabGroup group = section(
                parse("include-code::./JdkRegexpConfiguration[tag=snippet,indent=0,chomp=-tags]"),
                "aop-api-pointcuts-regex"
        )
                .blocks()
                .stream()
                .filter(block -> block
                        .kind() == BlockKind.TAB_GROUP)
                .findFirst()
                .orElseThrow()
                .tabGroup();

        assertEquals(
                VariantGroupType.LANGUAGE,
                group
                        .groupType()
        );
        assertEquals(
                List
                        .of(
                                "Java",
                                "Kotlin",
                                "Xml"
                        ),
                group
                        .variants()
                        .stream()
                        .map(variant -> variant
                                .label())
                        .toList()
        );
        assertEquals(
                group
                        .variants()
                        .getFirst()
                        .variantKey(),
                group
                        .defaultVariant()
        );
        assertEquals(
                "@Bean\npublic Object pointcut() {\n\treturn null;\n}\n",
                code(
                        group,
                        0
                )
                        .text()
        );
        assertEquals(
                "xml",
                code(
                        group,
                        2
                )
                        .language()
        );
        assertEquals(
                "<bean id=\"pointcut\"/>\n",
                code(
                        group,
                        2
                )
                        .text()
        );
    }

    @Test
    @DisplayName("leveloffset partial은 한 단계 아래 섹션, partial 안 링크 속성은 링크 없는 글, 인용은 ROOT 모듈 없는 읽기 URL")
    void includesPartialWithLevelOffset() {

        StructuredDocument document = parse("include::partial$web/forwarded.adoc[leveloffset=+1]");
        StructuredSection forwarded = document
                .sections()
                .stream()
                .filter(section -> section
                        .headingPath()
                        .getLast()
                        .equals("Forwarded Headers"))
                .findFirst()
                .orElseThrow();
        StructuredSection regex = section(
                document,
                "aop-api-pointcuts-regex"
        );

        assertEquals(
                2,
                forwarded
                        .level()
        );
        assertEquals(
                "RFC 7239 defines the header.",
                forwarded
                        .blocks()
                        .getFirst()
                        .text()
        );
        assertTrue(regex
                .blocks()
                .getFirst()
                .text()
                .contains("See the JdkRegexpMethodPointcut class."));
        assertFalse(regex
                .blocks()
                .getFirst()
                .text()
                .contains("unresolved.invalid"));
        assertEquals(
                "https://docs.spring.io/spring-framework/reference/7.1/core/aop-api/pointcuts.html#aop-api-pointcuts-regex",
                regex
                        .citation()
                        .readerUrl()
        );
    }

    @Test
    @DisplayName("include-code의 모르는 속성과 숫자 아닌 indent, include의 모르는 속성은 ASCIIDOC_UNRESOLVED")
    void holdsUnknownAttributes() {

        for (String directive : List
                .of(
                        "include-code::./JdkRegexpConfiguration[tag=snippet,lines=1]",
                        "include-code::./JdkRegexpConfiguration[tag=snippet,indent=x]",
                        "include::partial$web/forwarded.adoc[lines=1]"
                )) {
            assertEquals(
                    HoldReason.ASCIIDOC_UNRESOLVED,
                    assertThrows(
                            DocumentHoldException.class,
                            () -> parse(directive)
                    )
                            .reason(),
                    directive
            );
        }
    }

    @Test
    @DisplayName("블록이 든 목록은 일반 모드와 달리 풀지 않고 BLOCK_NESTING_UNSUPPORTED")
    void holdsListWithBlock() {

        assertEquals(
                HoldReason.BLOCK_NESTING_UNSUPPORTED,
                assertThrows(
                        DocumentHoldException.class,
                        () -> parse("* one\n+\n----\ncode\n----")
                )
                        .reason()
        );
    }

    // 지시 줄 하나를 넣은 Framework 쪽 파싱
    private static StructuredDocument parse(String directive) {

        String page = """
                [[aop-api-pointcuts]]
                = Pointcut API

                [[aop-api-pointcuts-regex]]
                == Regular Expression Pointcuts

                See the {spring-framework-api}/aop/support/JdkRegexpMethodPointcut.html[`JdkRegexpMethodPointcut`] class.

                %s
                """
                .formatted(directive);
        Map<String, SourceDocument> includes = new TreeMap<>();

        for (List<String> file : List
                .of(
                        List
                                .of(
                                        PAGE,
                                        page
                                ),
                        List
                                .of(
                                        "framework-docs/modules/ROOT/partials/web/forwarded.adoc",
                                        "= Forwarded Headers\n\n{rfc-site}/rfc7239[RFC 7239] defines the header.\n"
                                ),
                        List
                                .of(
                                        "framework-docs/src/main/java/" + EXAMPLE + ".java",
                                        "package x;\n\npublic class JdkRegexpConfiguration {\n\n\t// tag::snippet[]\n\t@Bean\n\tpublic Object pointcut() {\n\t\treturn null;\n\t}\n\t// end::snippet[]\n}\n"
                                ),
                        List
                                .of(
                                        "framework-docs/src/main/kotlin/" + EXAMPLE + ".kt",
                                        "package x\n\nclass JdkRegexpConfiguration {\n\n\t// tag::snippet[]\n\t@Bean\n\tfun pointcut() = null\n\t// end::snippet[]\n}\n"
                                ),
                        List
                                .of(
                                        "framework-docs/src/main/resources/" + EXAMPLE + ".xml",
                                        "<beans>\n\t<!-- tag::snippet[] -->\n\t<bean id=\"pointcut\"/>\n\t<!-- end::snippet[] -->\n</beans>\n"
                                )
                )) {
            SourceDocument source = source(
                    file
                            .get(0),
                    file
                            .get(1)
            );

            includes
                    .put(
                            source
                                    .canonicalUrl(),
                            source
                    );
        }

        return SERVICE
                .parse(
                        includes
                                .get(RAW + PAGE),
                        includes
                );
    }

    // 저장소 경로 하나의 Framework 7.1.0 원본, 쪽은 REFERENCE
    private static SourceDocument source(
            String path,
            String text
    ) {

        String url = RAW + path;
        byte[] bytes = text
                .getBytes(StandardCharsets.UTF_8);

        return new SourceDocument(
                sha256(url
                        .getBytes(StandardCharsets.UTF_8)),
                "spring-framework",
                "7.1.0",
                path
                        .equals(PAGE) ? DocumentType.REFERENCE : DocumentType.EXAMPLE,
                url,
                url,
                url,
                "sha256:" + "5"
                        .repeat(64),
                sha256(bytes),
                bytes
        );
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

    // 탭 변형 하나의 첫 코드 블록
    private static Block code(
            TabGroup group,
            int ordinal
    ) {

        return group
                .variants()
                .get(ordinal)
                .blocks()
                .getFirst();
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
