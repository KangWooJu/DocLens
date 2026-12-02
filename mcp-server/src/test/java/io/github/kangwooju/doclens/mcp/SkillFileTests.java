package io.github.kangwooju.doclens.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import io.github.kangwooju.doclens.mcp.global.mcp.McpToolEndpoint;

@SpringBootTest
@Import(McpServerApplicationTests.TestStreams.class)
@DisplayName("spring-research Skill 파일")
class SkillFileTests {

    // mcp__<등록 이름>__ 접두어를 뗀 Tool 이름 모양의 낱말, 하이픈 모양도 잡아 실패 처리
    private static final Pattern TOOL_NAME = Pattern
            .compile("(?<![A-Za-z0-9])(?:mcp__\\S+?__)?((?:get|list|search)[_-][A-Za-z0-9_-]*)");

    // 머리 YAML의 최상위 키
    private static final Pattern FRONT_MATTER_KEY = Pattern
            .compile("(?m)^([A-Za-z][\\w-]*):[ \\t]*(.*)$");

    private static final String OPENING_FENCE = "---\n";

    private static final String CLOSING_FENCE = "\n---\n";

    @Autowired
    List<McpToolEndpoint> endpoints;

    @Test
    @DisplayName("머리 YAML의 name과 description 두 키")
    void frontMatterHasNameAndDescription() throws IOException {

        Map<String, String> keys = frontMatterKeys(skill());

        assertEquals(
                Set
                        .of(
                                "name",
                                "description"
                        ),
                keys
                        .keySet()
        );
        assertEquals(
                "spring-research",
                keys
                        .get("name")
        );
        assertFalse(keys
                .get("description")
                .isEmpty());
    }

    @Test
    @DisplayName("본문의 Tool 이름이 모두 서버가 광고하는 Tool")
    void bodyNamesOnlyAdvertisedTools() throws IOException {

        Set<String> advertised = endpoints
                .stream()
                .map(endpoint -> endpoint
                        .specification()
                        .tool()
                        .name())
                .collect(Collectors
                        .toSet());
        Set<String> named = toolNames(body(skill()));

        assertFalse(named
                .isEmpty());
        assertTrue(
                advertised
                        .containsAll(named),
                () -> "unknown tools: " + named
                        .stream()
                        .filter(name -> !advertised
                                .contains(name))
                        .toList()
        );
    }

    @Test
    @DisplayName("mcp 접두어 제거와 낱말 중간 일치 제외, 없는 Tool 이름도 추출")
    void extractsToolNameWords() {

        assertEquals(
                Set
                        .of(
                                "search_docs",
                                "get_nothing",
                                "list_versions",
                                "get_bogus",
                                "get_other"
                        ),
                toolNames("Call mcp__doclens__search_docs, then get_nothing; "
                        + "budget_tokens is not a tool, `list_versions(project)` is. "
                        + "Also mcp__<server>__get_bogus and mcp__doc-lens__get_other.")
        );
    }

    @Test
    @DisplayName("하이픈 Tool 이름 모양 낱말 추출, spring-research 같은 낱말 중간 일치 제외")
    void extractsHyphenToolNameWords() {

        assertEquals(
                Set
                        .of(
                                "search-docs",
                                "get-status",
                                "list-versions"
                        ),
                toolNames("Run search-docs, get-status and `list-versions` with spring-research.")
        );
    }

    @Test
    @DisplayName("CRLF 줄바꿈 정규화와 빈 값 키가 다음 줄을 값으로 삼지 않음")
    void frontMatterKeysStayOnTheirLine() {

        Map<String, String> keys = frontMatterKeys(unixLines(
                "---\r\nname: spring-research\r\ndescription:\r\nextra: value\r\n---\r\nbody\r\n"));

        assertEquals(
                Set
                        .of(
                                "name",
                                "description",
                                "extra"
                        ),
                keys
                        .keySet()
        );
        assertEquals(
                "",
                keys
                        .get("description")
        );
    }

    @Test
    @DisplayName("빈 머리 YAML의 단언 실패")
    void emptyFrontMatterFailsByAssertion() {

        assertThrows(
                AssertionFailedError.class,
                () -> frontMatterKeys("---\n---\nbody\n")
        );
    }

    // 저장소 skills 디렉터리의 spring-research Skill 전체, 줄바꿈은 \n
    private static String skill() throws IOException {

        String skillsDir = System
                .getProperty("doclens.skillsDir");

        assertNotNull(
                skillsDir,
                "system property doclens.skillsDir is not set; run the tests through Gradle"
        );

        return unixLines(Files
                .readString(Path
                        .of(
                                skillsDir,
                                "spring-research",
                                "SKILL.md"
                        )));
    }

    // CRLF 줄바꿈의 \n 변환
    private static String unixLines(String text) {

        return text
                .replace(
                        "\r\n",
                        "\n"
                );
    }

    // 머리 YAML 최상위 키와 값(앞뒤 공백 제거)
    private static Map<String, String> frontMatterKeys(String skill) {

        return FRONT_MATTER_KEY
                .matcher(frontMatter(skill))
                .results()
                .collect(Collectors
                        .toMap(
                                result -> result
                                        .group(1),
                                result -> result
                                        .group(2)
                                        .strip()
                        ));
    }

    // 첫 줄 --- 와 다음 --- 사이의 머리 YAML
    private static String frontMatter(String skill) {

        assertTrue(skill
                .startsWith(OPENING_FENCE));

        return skill
                .substring(
                        OPENING_FENCE
                                .length(),
                        frontMatterEnd(skill)
                );
    }

    // 머리 YAML 뒤의 본문
    private static String body(String skill) {

        return skill
                .substring(frontMatterEnd(skill) + CLOSING_FENCE
                        .length());
    }

    // 머리 YAML을 닫는 줄의 앞 줄바꿈 위치
    private static int frontMatterEnd(String skill) {

        int end = skill
                .indexOf(
                        CLOSING_FENCE,
                        OPENING_FENCE
                                .length() - 1
                );

        assertTrue(
                end >= OPENING_FENCE
                        .length(),
                "front matter is missing or empty"
        );

        return end;
    }

    // 글에서 Tool 이름 모양 낱말 모음
    private static Set<String> toolNames(String text) {

        return TOOL_NAME
                .matcher(text)
                .results()
                .map(result -> result
                        .group(1))
                .collect(Collectors
                        .toSet());
    }
}
