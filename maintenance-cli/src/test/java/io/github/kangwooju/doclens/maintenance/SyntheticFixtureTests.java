package io.github.kangwooju.doclens.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.maintenance.testsupport.SyntheticFixture;

@DisplayName("합성 fixture 생성기")
class SyntheticFixtureTests {

    @Test
    @DisplayName("같은 seed면 같은 행, 설계 크기 그대로")
    void isDeterministicWithDesignSizes() {

        SyntheticFixture first = SyntheticFixture
                .generate();
        SyntheticFixture second = SyntheticFixture
                .generate();

        assertEquals(
                first
                        .builds(),
                second
                        .builds()
        );
        assertEquals(
                first
                        .stages(),
                second
                        .stages()
        );
        assertEquals(
                first
                        .runs(),
                second
                        .runs()
        );
        assertEquals(
                5_000,
                first
                        .builds()
                        .size()
        );
        assertEquals(
                2_500,
                first
                        .builds()
                        .stream()
                        .filter(build -> build
                                .publicationSequence() != null)
                        .count()
        );
        assertEquals(
                20_000,
                first
                        .stages()
                        .size()
        );
        assertEquals(
                2_000,
                first
                        .runs()
                        .size()
        );
    }

    @Test
    @DisplayName("Pack마다 발행 번호는 1부터 빈틈없이 created_at 순서")
    void publicationSequencesAreContiguousPerPack() {

        Map<String, List<Long>> sequences = SyntheticFixture
                .generate()
                .builds()
                .stream()
                .filter(build -> build
                        .publicationSequence() != null)
                .sorted((left, right) -> left
                        .createdAt()
                        .compareTo(right
                                .createdAt()))
                .collect(Collectors
                        .groupingBy(
                                SyntheticFixture.Build::packId,
                                Collectors
                                        .mapping(
                                                SyntheticFixture.Build::publicationSequence,
                                                Collectors
                                                        .toList()
                                        )
                        ));

        sequences
                .forEach((packId, values) -> assertEquals(
                        LongStream
                                .rangeClosed(
                                        1,
                                        values
                                                .size()
                                )
                                .boxed()
                                .toList(),
                        values,
                        packId
                ));
    }
}
