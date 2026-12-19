package io.github.kangwooju.doclens.pipeline.parse.store;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.pipeline.parse.dto.AsciidocRules;
import io.github.kangwooju.doclens.pipeline.parse.dto.ParserProfile;
import io.github.kangwooju.doclens.pipeline.parse.dto.TabSelectors;
import io.github.kangwooju.doclens.pipeline.parse.type.ApprovalState;
import io.github.kangwooju.doclens.pipeline.parse.type.DefaultTabRule;
import io.github.kangwooju.doclens.pipeline.parse.type.VersionMarkerRule;

/** 등록된 파서 프로필 목록과 문서에 맞는 프로필 조회 */
@Component
public class ParserProfileStore {

    /**
     * Spring Boot Antora Reference 프로필, 선택자는 2026-11-20 실제 페이지 조사 결과
     * 실제 표본 15쪽(4.2.0 14쪽, 3.5.16 1쪽)과 대조해 사용자 승인, fixtureHashes는 그 표본의 원본 hash
     * 서버 표식 없는 Properties/YAML 탭은 YAML이 기본
     */
    public static final ParserProfile SPRING_BOOT_REFERENCE = new ParserProfile(
            "spring-antora-reference",
            "2",
            "spring-boot",
            DocumentType.REFERENCE,
            "https://docs\\.spring\\.io/spring-boot/(\\d+\\.\\d+(\\.\\d+)?/)?reference/.+\\.html",
            "article.doc",
            List
                    .of(
                            "div.breadcrumbs-container",
                            "div.admonitionblock.latest",
                            "div.section-summary",
                            "nav.pagination",
                            "p.page-author"
                    ),
            List
                    .of(
                            "h1#page-title",
                            "div.sect1 > h2",
                            "div.sect2 > h3",
                            "div.sect3 > h4",
                            "div.sect4 > h5",
                            "div.sect5 > h6"
                    ),
            new TabSelectors(
                    "div.openblock.tabs",
                    "li.tab"
            ),
            VersionMarkerRule.ANTORA_META_VERSION,
            List
                    .of(
                            "sha256:2a8f03465a046b34f6cc85b5f29f787a3777332113cbaa37c4c9d37587834fe3",
                            "sha256:cef846b83c4ba66d4f3712755e930d1bdc4d98b20f055b62159a0a0db87e85a3",
                            "sha256:99a52885a37288028d9c458a36b4064f3b2eb7352491a3ec778866cf36af1b6d",
                            "sha256:3b678758e11413663e539bf752dada845d5a621054d11c22fb51a470281d8ca3",
                            "sha256:1964b1b68107c0fc35ff2ec8fe56f488932f770edcdffacf576634034d7863bc",
                            "sha256:0bb5f5cca0859effbaa2ff2926c205166b166c66b13d7e3c5958420e528cd9f4",
                            "sha256:8979a91d13321894ccc2e0ab40959f412cd06b34cfc3fe731b185da8cc848bd6",
                            "sha256:c287fb96c41c199615be8679b6914ab77a5fd23d0f0fc02ac673d54099a16c79",
                            "sha256:4a375fac2790036d970f22e03cdaf5b71ef91afaabd71b24abc525d2179cbab4",
                            "sha256:aa91aad82739cb304e288769cf1dc66c415c06209ecd0592ac1ba7822fd8a3d6",
                            "sha256:4b944406cb1776e03a68da42b56ce01292827b54d927c4763f585ba125b154f1",
                            "sha256:7cb849dc385ad15053f26dfe2b9b69dc0cacfdf93336553e1418d360183711ee",
                            "sha256:3cf0976f9b2772685568fba5b2454fed77ae7180d5f6a867421fffaf058512c8",
                            "sha256:71139a8c9a7109b328d16edb6c05415cedbcadf85b2fa4622a68c2f16180b203",
                            "sha256:1d1e5c44673a43e4ab1ec702a7244c2331074dcf138f0e124f0682582d203ac1"
                    ),
            ApprovalState.ENABLED,
            DefaultTabRule.FIRST_IN_SOURCE_ORDER,
            List
                    .of("yaml"),
            Map
                    .of(
                            "Java",
                            "java",
                            "Kotlin",
                            "kotlin",
                            "Groovy",
                            "groovy",
                            "Maven",
                            "maven",
                            "Gradle",
                            "gradle",
                            "Properties",
                            "properties",
                            "YAML",
                            "yaml"
                    ),
            Map
                    .of(
                            VariantGroupType.LANGUAGE,
                            Set
                                    .of(
                                            "java",
                                            "kotlin",
                                            "groovy"
                                    ),
                            VariantGroupType.BUILD_TOOL,
                            Set
                                    .of(
                                            "maven",
                                            "gradle"
                                    ),
                            VariantGroupType.CONFIG_STYLE,
                            Set
                                    .of(
                                            "properties",
                                            "yaml"
                                    )
                    ),
            null
    );

    /**
     * Spring Boot GitHub AsciiDoc Reference 프로필, 같은 commit의 include를 써서 HTML로 바꾼 뒤 HTML 프로필과 같은 선택자로 읽음
     * 버전 근거는 문서 URL의 commit
     * 실제 표본 24개(4.1.3 12쪽, 4.1.2 12쪽)를 같은 판 live 쪽과 대조하고 독립 검사 뒤 사용자 승인
     * fixtureHashes는 그 표본의 원본 hash, 두 판 bytes가 같은 8쪽은 한 번만
     * 생성 partial은 원본에 없어 표지 한 줄, 잔여 허용 항목은 원문 저자 실수 한 곳
     */
    public static final ParserProfile SPRING_BOOT_ASCIIDOC_REFERENCE = new ParserProfile(
            "spring-boot-asciidoc-reference",
            "1",
            "spring-boot",
            DocumentType.REFERENCE,
            "https://raw\\.githubusercontent\\.com/spring-projects/spring-boot/[0-9a-f]{40}/documentation/spring-boot-docs/src/docs/antora/modules/reference/pages/.+\\.adoc",
            "article.doc",
            List
                    .of(),
            SPRING_BOOT_REFERENCE
                    .headingSelectors(),
            SPRING_BOOT_REFERENCE
                    .tabSelectors(),
            VersionMarkerRule.COMMIT_PINNED_URL,
            List
                    .of(
                            "sha256:bb4e0aabdc6e19dd086ab3a51234bb11af6c8385cbbe87fcab680f2d95757939",
                            "sha256:9af75f39400ac618e66086670e5f44f57afcec242f43b8a302549aae37edd7c6",
                            "sha256:977cf3fc0a2ad3f9493ec67e854acbeebb92211bcec4e964c858b6613d7b1e5a",
                            "sha256:29ad818a12e042a013607e76055919c5c2c41a32aec5d806faa478bf378d9050",
                            "sha256:b856d4bf173c42208c29e51d05de77507e54ed6b9be4bd3ee808dd76f0e5b1e5",
                            "sha256:474ce651b7c052990c481309eae4c2b5b800d8f0f7db022c0171af7e2c1b7b4e",
                            "sha256:04dfd63e9da52f4f74913158e3b1cd31ca6c634ad7deffd465555d336b9e878a",
                            "sha256:d95db9e5f6e47ad5489a088d5a40a8e762b8506d8a1c52b26d6b3d60f5b23d0b",
                            "sha256:90ba4998126faef910f5cf0b46141c6d34c6764b8520a1d0284f459a51f9874a",
                            "sha256:4f883a716affc8098eb4d5539e5dbdfe37e71a7d463823dcb5a400b89c6a74e6",
                            "sha256:6880a855e84ce515ef692d626b629f82d6373d4cbaf0e732ca3217b6982b1da3",
                            "sha256:651902e5735ce77f32d24808ae7ee95dbb90ca99780db0096852231a492c0028",
                            "sha256:c29a4e1d7a946d6dce7e7770ce848bbb3ff0649221dddfcab7f0ea743d2b0ee0",
                            "sha256:c2abfb0e59e211f73b989cf96ea0f9a91fca11af1d16b8eccfdffb824c8f6b02",
                            "sha256:815f9fc63af0be0e9737dce1f091bfd74c836eab9cf7f565fad53dbb24d836bc",
                            "sha256:e05598b0083e3c15f850ac52b3655af90334c041b5b72e75a0548e96a951d23e"
                    ),
            ApprovalState.ENABLED,
            SPRING_BOOT_REFERENCE
                    .defaultTabRule(),
            SPRING_BOOT_REFERENCE
                    .preferredDefaultLabels(),
            SPRING_BOOT_REFERENCE
                    .canonicalLabels(),
            SPRING_BOOT_REFERENCE
                    .groupTypes(),
            new AsciidocRules(
                    "https://docs.spring.io/spring-boot/",
                    "https://github.com/spring-projects/spring-boot/blob/",
                    "documentation/spring-boot-docs/src/docs/antora/modules/",
                    "documentation/spring-boot-docs/src/main/",
                    Map
                            .of(
                                    "java",
                                    "documentation/spring-boot-docs/src/main/java/org/springframework/boot/docs/",
                                    "kotlin",
                                    "documentation/spring-boot-docs/src/main/kotlin/org/springframework/boot/docs/"
                            ),
                    List
                            .of(
                                    "ROOT:partial$starters/",
                                    "ROOT:partial$propertydefaults/",
                                    "ROOT:partial$application/",
                                    "ROOT:partial$logging/",
                                    "ROOT:example$remote-spring-application.txt"
                            ),
                    List
                            .of(
                                    "url-",
                                    "code-",
                                    "apiref-"
                            ),
                    List
                            .of("web/spring-graphql.adoc|include-code::RSocketGraphQlClientExample["),
                    Map
                            .of(
                                    "build-type",
                                    "opensource",
                                    "hide-uri-scheme",
                                    ""
                            ),
                    "version-spring-boot",
                    null
            )
    );

    /**
     * Spring Boot 3.x GitHub AsciiDoc Reference 프로필, 3.x 저장소의 spring-boot-project/ 경로
     * 4.x 프로필과 규칙이 같고 경로 접두 넷만 다름, 잔여 허용 항목도 같음(3.5.16 web/spring-graphql.adoc에 같은 잔여)
     * fixtureHashes는 3.5.16 표본 10쪽의 원본 hash
     * 표본 10쪽을 원문 adoc와 독립 대조해 불일치 0(제목 304, 코드 블록 429, 다른 module xref 45) 뒤 ENABLED
     */
    public static final ParserProfile SPRING_BOOT_ASCIIDOC_REFERENCE_3X = new ParserProfile(
            "spring-boot-asciidoc-reference-3x",
            "1",
            "spring-boot",
            DocumentType.REFERENCE,
            "https://raw\\.githubusercontent\\.com/spring-projects/spring-boot/[0-9a-f]{40}/spring-boot-project/spring-boot-docs/src/docs/antora/modules/reference/pages/.+\\.adoc",
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .rootSelector(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .excludedSelectors(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .headingSelectors(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .tabSelectors(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .versionMarkerRule(),
            List
                    .of(
                            "sha256:be839b17214696dc9be7474e02570dddbd5c1b0abd8994366a843b6872a7d2c7",
                            "sha256:7f9e66c4fef2e71b42498a2f0dbd97e2aa9aaa785e7fe7241071e560f47f9ec7",
                            "sha256:99a46879b7178487c497ec9c5ccf51a66a9a9036a54150198392f79f214ac750",
                            "sha256:9e328367a0e2f5854325acf98feed9ff2d74e32077b0268772f54ebd99dc96aa",
                            "sha256:f2e34859ceabc00731586855a9a0dcebefd78c5c48992a75dcf0bee9c6027e67",
                            "sha256:3d0de3ba711c32a99518ca4affeeb06112c6bb372b70c6829b89c8d1bb697c03",
                            "sha256:26039436198268f3f8861439a0e59d41058c7bd2649e1b595def95c883c7ffe2",
                            "sha256:7c8d095b798d8d01ada036b0f8b50213bb5d83b29f461a95a8c25c3bab818a0f",
                            "sha256:c58e51049f97ae1ae0d2086439d6fb7e961204fd1ff3e272c8007ba6a85e873d",
                            "sha256:d1790524557557f51aba66ddec8bc69fe47d57efaa1272f787713331cc526eb3"
                    ),
            ApprovalState.ENABLED,
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .defaultTabRule(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .preferredDefaultLabels(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .canonicalLabels(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .groupTypes(),
            new AsciidocRules(
                    SPRING_BOOT_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .readerUrlRoot(),
                    SPRING_BOOT_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .sourceViewRoot(),
                    "spring-boot-project/spring-boot-docs/src/docs/antora/modules/",
                    "spring-boot-project/spring-boot-docs/src/main/",
                    Map
                            .of(
                                    "java",
                                    "spring-boot-project/spring-boot-docs/src/main/java/org/springframework/boot/docs/",
                                    "kotlin",
                                    "spring-boot-project/spring-boot-docs/src/main/kotlin/org/springframework/boot/docs/"
                            ),
                    SPRING_BOOT_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .generatedIncludes(),
                    SPRING_BOOT_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .linkAttributePrefixes(),
                    SPRING_BOOT_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .residueAllowlist(),
                    SPRING_BOOT_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .attributes(),
                    SPRING_BOOT_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .exactVersionAttribute(),
                    null
            )
    );

    /**
     * Spring Framework 6.2, 7.x GitHub AsciiDoc Reference 프로필, framework-docs/ 아래 Antora ROOT 모듈 하나
     * include-code 언어 뿌리와 링크 속성 이름은 v7.1.0 framework-docs/antora.yml, 6.2.19는 같고 7.0.11은 code 링크 값 하나만 다름
     * 예시 원본 examples/docs-src는 symlink라 실제 경로 src/main/ 아래를 씀, XML 예시 탭은 언어 탭(U-3)
     * 잔여 허용 항목은 원문이 \{version}으로 이스케이프한 URI 템플릿 글자
     * 표본 11쪽을 원문 adoc와 독립 대조해 불일치 0(제목 102, 코드 블록 243, 탭 묶음 99)이라 ENABLED, fixtureHashes는 표본 11쪽(7.1.0 6쪽, 6.2.19 5쪽)의 원본 hash
     */
    public static final ParserProfile SPRING_FRAMEWORK_ASCIIDOC_REFERENCE = new ParserProfile(
            "spring-framework-asciidoc-reference",
            "1",
            "spring-framework",
            DocumentType.REFERENCE,
            "https://raw\\.githubusercontent\\.com/spring-projects/spring-framework/[0-9a-f]{40}/framework-docs/modules/ROOT/pages/.+\\.adoc",
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .rootSelector(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .excludedSelectors(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .headingSelectors(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .tabSelectors(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .versionMarkerRule(),
            List
                    .of(
                            "sha256:c1bbaf6954b1168aeb234b3e9e03e356a3fec7bea027c77c3c7c792baf5a6b1f",
                            "sha256:cca7025e7a67fee5c229f70241a02eef0a96dba8fcdcbc1d5853b405e31ef11b",
                            "sha256:12c365e6bdad92f04ca5310a8e11cd3a447e779ed8331be6762712fcf7ec4a0e",
                            "sha256:6fc95dc3252bfdb92a7f1249500d5975c51db9154814a6d9b566d9b4fa4035e2",
                            "sha256:dc0631dadf9b6dcfe9da218eee70739a92576204a06fe3e4c644c3b29f363bf2",
                            "sha256:9e0eae93d274372392f0056b426a59570317210d3eb38c398517a8c93fed27df",
                            "sha256:262538475c5be9ebd24da8a7eb0b19f12c5ea2ee1f7f1b05acae56225402a67d",
                            "sha256:ce76c5f680265c6d1034fd033d289920edd636dcd52631f331a6220176d90212",
                            "sha256:9c24092382ebb58b3b0ff495d442f5a2a1d8cd08cc80ae045225384c112482eb",
                            "sha256:37b590719b4ceed7c39f4e005be7e8279a868b900c1536814aa5ec75626c346a",
                            "sha256:9bf9b1fdb76ede11c7f806ce2f904cd490984b90dbb1190256a7c1cdea4d1e95"
                    ),
            ApprovalState.ENABLED,
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .defaultTabRule(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .preferredDefaultLabels(),
            Map
                    .of(
                            "Java",
                            "java",
                            "Kotlin",
                            "kotlin",
                            "Groovy",
                            "groovy",
                            "Xml",
                            "xml",
                            "XML",
                            "xml",
                            "Maven",
                            "maven",
                            "Gradle",
                            "gradle",
                            "Properties",
                            "properties",
                            "YAML",
                            "yaml"
                    ),
            Map
                    .of(
                            VariantGroupType.LANGUAGE,
                            Set
                                    .of(
                                            "java",
                                            "kotlin",
                                            "groovy",
                                            "xml"
                                    ),
                            VariantGroupType.BUILD_TOOL,
                            Set
                                    .of(
                                            "maven",
                                            "gradle"
                                    ),
                            VariantGroupType.CONFIG_STYLE,
                            Set
                                    .of(
                                            "properties",
                                            "yaml"
                                    )
                    ),
            new AsciidocRules(
                    "https://docs.spring.io/spring-framework/reference/",
                    "https://github.com/spring-projects/spring-framework/blob/",
                    "framework-docs/modules/",
                    "framework-docs/modules/ROOT/examples/",
                    Map
                            .of(
                                    "java",
                                    "framework-docs/src/main/java/org/springframework/docs/",
                                    "kotlin",
                                    "framework-docs/src/main/kotlin/org/springframework/docs/",
                                    "xml",
                                    "framework-docs/src/main/resources/org/springframework/docs/"
                            ),
                    List
                            .of(),
                    List
                            .of(
                                    "spring-site",
                                    "spring-site-blog",
                                    "spring-site-cve",
                                    "spring-site-guides",
                                    "spring-site-projects",
                                    "spring-site-tools",
                                    "spring-github-org",
                                    "spring-framework-github",
                                    "spring-framework-code",
                                    "spring-framework-issues",
                                    "spring-framework-wiki",
                                    "docs-site",
                                    "spring-framework-docs-root",
                                    "spring-framework-api",
                                    "spring-framework-api-kdoc",
                                    "spring-framework-reference",
                                    "spring-boot-docs",
                                    "spring-boot-docs-ref",
                                    "spring-boot-issues",
                                    "docs-spring-gemfire",
                                    "docs-spring-security",
                                    "docs-spring-session",
                                    "aspectj-site",
                                    "aspectj-docs",
                                    "aspectj-api",
                                    "aspectj-docs-devguide",
                                    "aspectj-docs-progguide",
                                    "assertj-docs",
                                    "baeldung-blog",
                                    "bean-validation-site",
                                    "graalvm-docs",
                                    "hibernate-validator-site",
                                    "jackson-docs",
                                    "jackson-github-org",
                                    "java-api",
                                    "java-tutorial",
                                    "JSR",
                                    "kotlin-site",
                                    "kotlin-docs",
                                    "kotlin-api",
                                    "kotlin-coroutines-api",
                                    "kotlin-github-org",
                                    "kotlin-issues",
                                    "micrometer-docs",
                                    "micrometer-context-propagation-docs",
                                    "petclinic-github-org",
                                    "reactive-streams-site",
                                    "reactive-streams-spec",
                                    "reactor-github-org",
                                    "reactor-site",
                                    "rsocket-github-org",
                                    "rsocket-java",
                                    "rsocket-java-code",
                                    "rsocket-protocol-extensions",
                                    "rsocket-site",
                                    "rfc-site",
                                    "sockjs-client",
                                    "sockjs-protocol",
                                    "sockjs-protocol-site",
                                    "stackoverflow-site",
                                    "stackoverflow-questions",
                                    "stackoverflow-spring-tag",
                                    "stackoverflow-spring-kotlin-tags",
                                    "testcontainers-site",
                                    "vavr-docs"
                            ),
                    List
                            .of(
                                    "web/webflux/config.adoc|{version}",
                                    "web/webmvc/mvc-config/api-version.adoc|{version}"
                            ),
                    Map
                            .of(
                                    "hide-uri-scheme",
                                    ""
                            ),
                    "spring-version",
                    null
            )
    );

    /**
     * Spring Framework 5.3 GitHub AsciiDoc Reference 프로필, src/docs/asciidoc/ 바로 아래 장 하나가 쪽 하나인 일반 Asciidoctor 문서
     * 버전 속성과 링크 속성은 gradle/docs.gradle의 값, 링크 속성은 글만 남김
     * 제목 선택자에 7단계 제목, 제외 선택자에 자동 목차 추가
     * 경고 허용 두 줄은 testing.adoc의 DirtiesContext 예제 6개에서 나는 callout 번호 경고, 건수가 다르면 보류
     * 5.3.39 전체 10쪽(절 1,422, 코드 블록 2,717, 탭 묶음 957)을 원문 adoc와 대조하고 승인받아 ENABLED, 다른 5.3.x를 등록할 때마다 전체 쪽 대조
     * 알려진 차이는 빠진 예제 제목 6개와 Asciidoctor가 코드 안 기호를 서식으로 읽은 코드 블록 5개
     */
    public static final ParserProfile SPRING_FRAMEWORK_ASCIIDOC_REFERENCE_5X = new ParserProfile(
            "spring-framework-asciidoc-reference-5x",
            "1",
            "spring-framework",
            DocumentType.REFERENCE,
            "https://raw\\.githubusercontent\\.com/spring-projects/spring-framework/[0-9a-f]{40}/src/docs/asciidoc/[^/]+\\.adoc",
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE
                    .rootSelector(),
            List
                    .of("div.toc"),
            List
                    .of(
                            "h1",
                            "div.sect1 > h2",
                            "div.sect2 > h3",
                            "div.sect3 > h4",
                            "div.sect4 > h5",
                            "div.sect5 > h6",
                            "div.sect6 > h7"
                    ),
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE
                    .tabSelectors(),
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE
                    .versionMarkerRule(),
            List
                    .of(),
            ApprovalState.ENABLED,
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE
                    .defaultTabRule(),
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE
                    .preferredDefaultLabels(),
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE
                    .canonicalLabels(),
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE
                    .groupTypes(),
            new AsciidocRules(
                    "https://docs.spring.io/spring-framework/docs/{version}/reference/html/",
                    SPRING_FRAMEWORK_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .sourceViewRoot(),
                    null,
                    null,
                    Map
                            .of(),
                    List
                            .of(),
                    List
                            .of(
                                    "api-spring-framework",
                                    "docs-spring-framework",
                                    "spring-framework-main-code",
                                    "doc-root"
                            ),
                    List
                            .of(
                                    "testing.adoc|6|callout list item index: expected 2, got 1",
                                    "testing.adoc|6|no callout found for <2>"
                            ),
                    Map
                            .of(
                                    "idprefix",
                                    "",
                                    "idseparator",
                                    "-",
                                    "hide-uri-scheme",
                                    ""
                            ),
                    "spring-version",
                    "src/docs/asciidoc/"
            )
    );

    /**
     * Spring Boot 2.7 GitHub AsciiDoc Reference 프로필, src/docs/asciidoc/ 바로 아래 장 하나가 쪽 하나인 일반 Asciidoctor 문서
     * 예시 뿌리와 탭은 3.x 프로필, 제목 선택자는 Framework 5.x 프로필과 같음
     * 링크 속성은 버전마다 값이 달라 글만 남김, sectnums!는 사이트가 붙이는 제목 번호를 끔
     * 생성 파일과 예시 실행 결과 셋은 저장소에 없어 표지 한 줄
     * 알려진 차이는 한 문단의 `x.*` 둘을 Asciidoctor가 굵은 글씨로 읽어 *가 빠진 설정 이름 4곳(배너와 Elasticsearch WebClient 절)
     * 2.7.18의 등록 9쪽(절 524, 코드 블록 678, 탭 묶음 203)을 원문 adoc와 대조하고 승인받아 ENABLED, 다른 2.7.x를 등록할 때마다 전체 쪽 대조
     */
    public static final ParserProfile SPRING_BOOT_ASCIIDOC_REFERENCE_2X = new ParserProfile(
            "spring-boot-asciidoc-reference-2x",
            "1",
            "spring-boot",
            DocumentType.REFERENCE,
            "https://raw\\.githubusercontent\\.com/spring-projects/spring-boot/[0-9a-f]{40}/spring-boot-project/spring-boot-docs/src/docs/asciidoc/[^/]+\\.adoc",
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .rootSelector(),
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE_5X
                    .excludedSelectors(),
            SPRING_FRAMEWORK_ASCIIDOC_REFERENCE_5X
                    .headingSelectors(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .tabSelectors(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .versionMarkerRule(),
            List
                    .of(),
            ApprovalState.ENABLED,
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .defaultTabRule(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .preferredDefaultLabels(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .canonicalLabels(),
            SPRING_BOOT_ASCIIDOC_REFERENCE
                    .groupTypes(),
            new AsciidocRules(
                    "https://docs.spring.io/spring-boot/docs/{version}/reference/html/",
                    SPRING_BOOT_ASCIIDOC_REFERENCE
                            .asciidoc()
                            .sourceViewRoot(),
                    null,
                    SPRING_BOOT_ASCIIDOC_REFERENCE_3X
                            .asciidoc()
                            .rootExamplesPath(),
                    SPRING_BOOT_ASCIIDOC_REFERENCE_3X
                            .asciidoc()
                            .includeCodePaths(),
                    List
                            .of(
                                    "starters/",
                                    "devtools-property-defaults.adoc",
                                    "example-output/"
                            ),
                    List
                            .of(
                                    "spring-",
                                    "micrometer-",
                                    "github-issues",
                                    "dynatrace-help",
                                    "embedded-mongo-",
                                    "gradle-docs",
                                    "java-api",
                                    "jooq-",
                                    "kotlin-docs",
                                    "lettuce-",
                                    "tomcat-docs"
                            ),
                    List
                            .of(),
                    Map
                            .of(
                                    "sectnums!",
                                    "",
                                    "spring-application-output",
                                    "example-output/spring-application.txt",
                                    "logging-format-output",
                                    "example-output/logging-format.txt",
                                    "remote-spring-application-output",
                                    "example-output/remote-spring-application.txt"
                            ),
                    "spring-boot-version",
                    "spring-boot-project/spring-boot-docs/src/docs/asciidoc/"
            )
    );

    private final List<ParserProfile> profiles;

    /** 기본 등록 프로필 */
    public ParserProfileStore() {

        this(List
                .of(
                        SPRING_BOOT_REFERENCE,
                        SPRING_BOOT_ASCIIDOC_REFERENCE,
                        SPRING_BOOT_ASCIIDOC_REFERENCE_3X,
                        SPRING_FRAMEWORK_ASCIIDOC_REFERENCE,
                        SPRING_FRAMEWORK_ASCIIDOC_REFERENCE_5X,
                        SPRING_BOOT_ASCIIDOC_REFERENCE_2X
                ));
    }

    /** 지정한 프로필 목록 */
    public ParserProfileStore(List<ParserProfile> profiles) {

        this.profiles = List
                .copyOf(profiles);
    }

    /** 등록한 프로필 전체, 등록 순서 그대로 */
    public List<ParserProfile> profiles() {

        return profiles;
    }

    /** project, 문서 유형, 최종 URL이 모두 맞는 첫 프로필, 승인 상태는 보지 않음 */
    public Optional<ParserProfile> find(
            String project,
            DocumentType documentType,
            String finalUrl
    ) {

        return profiles
                .stream()
                .filter(profile -> profile
                        .project()
                        .equals(project))
                .filter(profile -> profile
                        .documentType() == documentType)
                .filter(profile -> Pattern
                        .compile(profile
                                .urlPattern())
                        .matcher(finalUrl)
                        .matches())
                .findFirst();
    }
}
