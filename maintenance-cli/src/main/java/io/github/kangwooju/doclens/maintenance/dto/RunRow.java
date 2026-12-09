package io.github.kangwooju.doclens.maintenance.dto;

import java.time.Instant;

/**
 * collector run 한 행과 job, scheduler run 상태
 */
public record RunRow(
        String runId,
        String jobId,
        String jobState,
        String discoveryState,
        Instant startedAt,
        Long readinessSequence,
        String schedulerState
) {
}
