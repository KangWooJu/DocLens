package io.github.kangwooju.doclens.pipeline.parse.helper;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("include-code indent 들여쓰기")
class IncludeCodeIndentTests {

    @Test
    @DisplayName("Asciidoctor adjust_indentation 표, 빈 줄은 그대로, 앞 공백 없는 줄이 있으면 지우지 않고 음수면 원문")
    void reindentsLikeAsciidoctor() {

        List<List<Object>> rows = List
                .of(
                        List
                                .of(
                                        "\t@Bean\n\tpublic Object bean() {\n\t\treturn null;\n\t}\n",
                                        0,
                                        "@Bean\npublic Object bean() {\n\treturn null;\n}\n"
                                ),
                        List
                                .of(
                                        "    a\n\n      b\n",
                                        0,
                                        "a\n\n  b\n"
                                ),
                        List
                                .of(
                                        "    a\n      b\n",
                                        2,
                                        "  a\n    b\n"
                                ),
                        List
                                .of(
                                        "a\n    b\n",
                                        0,
                                        "a\n    b\n"
                                ),
                        List
                                .of(
                                        "a\n    b\n",
                                        1,
                                        " a\n     b\n"
                                ),
                        List
                                .of(
                                        "    a\n",
                                        -1,
                                        "    a\n"
                                )
                );

        for (List<Object> row : rows) {
            assertEquals(
                    row
                            .get(2),
                    AsciidocHtmlHelper
                            .reindent(
                                    (String) row
                                            .get(0),
                                    (Integer) row
                                            .get(1)
                            ),
                    String
                            .valueOf(row)
            );
        }
    }
}
