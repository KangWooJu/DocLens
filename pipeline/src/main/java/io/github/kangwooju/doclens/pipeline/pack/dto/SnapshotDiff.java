package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.List;
import java.util.UUID;

/** 같은 Pack 바로 앞 발행 Build와 비교한 원본 documentId 차이, 앞 Build가 없으면 previousBuildId null이고 모두 added */
public record SnapshotDiff(
        UUID previousBuildId,
        List<String> added,
        List<String> removed,
        List<String> changed
) {

    /** 로그 한 줄에 붙일 차이, 종류마다 수와 앞 cap개 documentId */
    public String summary(int cap) {

        return "previousBuildId=" + (previousBuildId == null ? "-" : previousBuildId)
                + " added=" + added
                        .size()
                + " removed=" + removed
                        .size()
                + " changed=" + changed
                        .size()
                + " addedIds=" + head(
                        added,
                        cap
                )
                + " removedIds=" + head(
                        removed,
                        cap
                )
                + " changedIds=" + head(
                        changed,
                        cap
                );
    }

    // 앞 cap개, 넘으면 끝에 ... 표시
    private static String head(
            List<String> ids,
            int cap
    ) {

        if (ids
                .size() <= cap) {
            return ids
                    .toString();
        }

        return ids
                .subList(
                        0,
                        cap
                )
                .toString() + "...";
    }
}
