package io.github.kangwooju.doclens.maintenance.dto;

import java.util.List;
import java.util.Map;

/**
 * status 결과, 창 안 Build와 단계 영수증, Pack별 발행, collector run
 */
public record StatusReport(
        String command,
        String asOf,
        int days,
        Builds builds,
        List<Publication> publications,
        Runs collectorRuns
) {

    /** 창 안 Build 수, 상태별 수, 목록 */
    public record Builds(
            long total,
            Map<String, Long> byStatus,
            List<BuildItem> items
    ) {
    }

    /** Build 한 행과 단계 영수증 */
    public record BuildItem(
            String buildId,
            String packId,
            String status,
            String createdAt,
            Long publicationSequence,
            String publishedAt,
            List<StageItem> stages
    ) {

        /** 단계 영수증을 채운 사본 */
        public BuildItem withStages(List<StageItem> receipts) {

            return new BuildItem(
                    buildId,
                    packId,
                    status,
                    createdAt,
                    publicationSequence,
                    publishedAt,
                    receipts
            );
        }
    }

    /** 단계 영수증 하나 */
    public record StageItem(
            String stage,
            int itemCount
    ) {
    }

    /** Pack 하나의 최고 발행 번호와 발행 Build 수 */
    public record Publication(
            String packId,
            Long latestSequence,
            long publishedCount
    ) {
    }

    /** 창 안 collector run 수와 목록 */
    public record Runs(
            long total,
            List<RunItem> items
    ) {
    }

    /** collector run 한 행, job 상태, 보낸 scheduler run 상태 */
    public record RunItem(
            String runId,
            String jobId,
            String jobState,
            String discoveryState,
            String startedAt,
            Long readinessSequence,
            String schedulerState
    ) {
    }
}
