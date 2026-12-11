package io.github.kangwooju.doclens.pipeline.pack.policy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.pipeline.pack.dto.LegalCopy;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalEvidence;

/**
 * 발행 관문 C1 위반 판정, 고정본 확인, 커밋 대조, Pack 메타 대조, 청크 알림 줄 보존
 * 위반이 하나라도 있으면 Build를 FAILED로 끝내 발행을 막음
 */
@Component
public class LegalGatePolicy {

    /** 허용 SPDX 식별자와 NOTICE 틀에 넣는 라이선스 이름 */
    public static final Map<String, String> LICENSE_NAMES = Map
            .of(
                    "Apache-2.0",
                    "Apache License, Version 2.0"
            );

    /** 보고 JSON과 로그의 관문 방식, 위반이 있으면 발행 차단 */
    public static final String MODE = "block";

    /** 판정 재료의 위반 목록, 없으면 빈 목록 */
    public List<String> violations(LegalEvidence evidence) {

        List<String> violations = new ArrayList<>();
        LegalCopy copy = evidence
                .copy();

        if (copy == null) {
            violations
                    .add("no pinned legal copy for " + evidence
                            .project() + "-" + evidence
                                    .exactVersion());
        } else {
            if (!copy
                    .filesMatch()) {
                violations
                        .add("pinned copy files of " + evidence
                                .project() + "-" + evidence
                                        .exactVersion() + " differ from the sha256 in source.json");
            }

            if (!LICENSE_NAMES
                    .containsKey(copy
                            .license())) {
                violations
                        .add("license " + copy
                                .license() + " is not in the allow-list");
            }

            String marker = "/" + copy
                    .commit() + "/";

            for (String url : evidence
                    .urls()) {
                if (copy
                        .commit()
                        .isEmpty() || !url
                                .contains(marker)) {
                    violations
                            .add("source url does not pin commit " + copy
                                    .commit() + ": " + url);
                }
            }
        }

        for (Map.Entry<String, String> expected : evidence
                .expected()
                .entrySet()) {
            if (!Objects
                    .equals(
                            expected
                                    .getValue(),
                            evidence
                                    .stored()
                                    .get(expected
                                            .getKey())
                    )) {
                violations
                        .add("pack_meta " + expected
                                .getKey() + " differs from the pinned copies and the source files");
            }
        }

        for (String unreadable : evidence
                .unreadable()) {
            violations
                    .add("source not readable: " + unreadable);
        }

        for (String line : evidence
                .unpreserved()) {
            violations
                    .add("notice line not found byte for byte in its sources: " + line);
        }

        return violations;
    }
}
