package io.github.kangwooju.doclens.pipeline.pack.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("원본 차이 로그 한 줄")
class SnapshotDiffTests {

    @Test
    @DisplayName("수는 전부 세고 documentId는 종류마다 앞 cap개까지, 넘으면 끝에 ...")
    void capsIds() {

        List<String> added = IntStream
                .range(
                        0,
                        25
                )
                .mapToObj(Integer::toString)
                .toList();
        UUID previous = UUID
                .fromString("00000000-0000-4000-8000-000000000001");

        assertEquals(
                "previousBuildId=" + previous + " added=25 removed=1 changed=0"
                        + " addedIds=" + added
                                .subList(
                                        0,
                                        20
                                ) + "..."
                        + " removedIds=[r] changedIds=[]",
                new SnapshotDiff(
                        previous,
                        added,
                        List
                                .of("r"),
                        List
                                .of()
                )
                        .summary(20)
        );
    }

    @Test
    @DisplayName("앞 발행 Build가 없으면 previousBuildId는 -")
    void marksFirstBuild() {

        assertEquals(
                "previousBuildId=- added=1 removed=0 changed=0 addedIds=[a] removedIds=[] changedIds=[]",
                new SnapshotDiff(
                        null,
                        List
                                .of("a"),
                        List
                                .of(),
                        List
                                .of()
                )
                        .summary(20)
        );
    }
}
