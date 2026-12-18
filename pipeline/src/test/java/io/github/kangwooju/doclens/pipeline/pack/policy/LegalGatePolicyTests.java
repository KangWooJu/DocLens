package io.github.kangwooju.doclens.pipeline.pack.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.pipeline.pack.dto.LegalCopy;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalEvidence;

@DisplayName("발행 관문 C1 위반 판정")
class LegalGatePolicyTests {

    private static final String COMMIT = "634e6fd6bc2e475d745c0bdceb8e775864f7f2ec";

    private final LegalGatePolicy policy = new LegalGatePolicy();

    @Test
    @DisplayName("고정본과 커밋, Pack 메타가 맞고 청크 알림 줄이 원본에 있으면 위반 없음")
    void acceptsMatchingEvidence() {

        assertEquals(
                List
                        .of(),
                policy
                        .violations(evidence(
                                copy(
                                        "Apache-2.0",
                                        "a"
                                ),
                                "{\"x\":1}",
                                List
                                        .of()
                        ))
        );
    }

    @Test
    @DisplayName("고정본 없음, 파일 sha256 불일치, 허용 밖 라이선스, 커밋 없는 URL, 메타 불일치, 원본에 없는 알림 줄을 각각 위반으로")
    void reportsEachViolation() {

        assertEquals(
                List
                        .of(
                                "no pinned legal copy for spring-boot-4.1.2",
                                "pack_meta sources differs from the pinned copies and the source files"
                        ),
                policy
                        .violations(evidence(
                                null,
                                "{\"x\":2}",
                                List
                                        .of()
                        ))
        );
        assertEquals(
                List
                        .of(
                                "pinned copy files of spring-boot-4.1.2 differ from the sha256 in source.json",
                                "license MIT is not in the allow-list",
                                "source url does not pin commit " + COMMIT + ": https://docs.spring.io/x.html",
                                "notice line not found byte for byte in its sources: sha256:1 Copyright X"
                        ),
                policy
                        .violations(new LegalEvidence(
                                "spring-boot",
                                "4.1.2",
                                copy(
                                        "MIT",
                                        "b"
                                ),
                                Map
                                        .of(),
                                Map
                                        .of(),
                                List
                                        .of(
                                                "https://raw.githubusercontent.com/spring-projects/spring-boot/" + COMMIT + "/a.adoc",
                                                "https://docs.spring.io/x.html"
                                        ),
                                List
                                        .of(),
                                List
                                        .of("sha256:1 Copyright X")
                        ))
        );
    }

    // 기대 메타 하나와 저장 메타 하나의 판정 재료
    private static LegalEvidence evidence(
            LegalCopy copy,
            String stored,
            List<String> unpreserved
    ) {

        return new LegalEvidence(
                "spring-boot",
                "4.1.2",
                copy,
                Map
                        .of(
                                "sources",
                                "{\"x\":1}"
                        ),
                Map
                        .of(
                                "sources",
                                stored
                        ),
                List
                        .of("https://raw.githubusercontent.com/spring-projects/spring-boot/" + COMMIT + "/a.adoc"),
                List
                        .of(),
                unpreserved
        );
    }

    // 라이선스와 파일 sha256을 정한 고정본
    private static LegalCopy copy(
            String license,
            String fileSha256
    ) {

        return new LegalCopy(
                "spring-boot",
                "4.1.2",
                "https://github.com/spring-projects/spring-boot",
                "v4.1.2",
                COMMIT,
                license,
                "LICENSE.txt",
                "a",
                fileSha256,
                "license text",
                "NOTICE.txt",
                "n",
                "n",
                "notice text",
                "",
                "",
                "",
                ""
        );
    }
}
