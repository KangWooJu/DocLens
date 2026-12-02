package io.github.kangwooju.doclens.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import io.github.kangwooju.doclens.mcp.global.mcp.McpToolEndpoint;

@SpringBootTest
@Import(McpServerApplicationTests.TestStreams.class)
@DisplayName("spring-research Skill 파일")
class SkillFileTests {

    // mcp__<등록 이름>__ 접두어를 뗀 Tool 이름 모양의 낱말
    private static final Pattern TOOL_NAME = Pattern
            .compile("\\b(?:mcp__\\w+?__)?((?:get|list|search)_\\w+)");

    // 머리 YAML의 최상위 키
    private static final Pattern FRONT_MATTER_KEY = Pattern
            .compile("(?m)^([A-Za-z][\\w-]*):\\s*(.*)$");

    private static final String OPENING_FENCE = "---\n";

    private static final String CLOSING_FENCE = "\n---\n";

    @Autowired
    List<McpToolEndpoint> endpoints;

    @Test
    @DisplayName("머리 YAML의 name과 description 두 키")
    void frontMatterHasNameAndDescription() throws IOException {

        Map<String, String> keys = FRONT_MATTER_KEY
                .matcher(frontMatter(skill()))
                .results()
                .collect(Collectors
                        .toMap(
                                result -> result
                                        .group(1),
                                result -> result
                                        .group(2)
                                        .strip()
                        ));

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
    @DisplayName("접두어 제거와 낱말 중간 일치 제외, 없는 Tool 이름도 추출")
    void extractsToolNameWords() {

        assertEquals(
                Set
                        .of(
                                "search_docs",
                                "get_nothing",
                                "list_versions"
                        ),
                toolNames("Call mcp__doclens__search_docs, then get_nothing; "
                        + "budget_tokens is not a tool, `list_versions(project)` is.")
        );
    }

    // 저장소 skills 디렉터리의 spring-research Skill 본문 전체
    private static String skill() throws IOException {

        return Files
                .readString(Path
                        .of(
                                System
                                        .getProperty("doclens.skillsDir"),
                                "spring-research",
                                "SKILL.md"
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

        assertTrue(end > 0);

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
