package io.github.kangwooju.doclens.maintenance.entity;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * collector.collection_runs 읽기 전용 매핑, job 하나에 run 하나
 */
@Entity
@Immutable
@Table(
        schema = "collector",
        name = "collection_runs"
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CollectionRun {

    @Id
    @Column(name = "run_id")
    private UUID runId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "job_id")
    private CollectorJob job;

    @Column(name = "discovery_state")
    private String discoveryState;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "readiness_sequence")
    private Long readinessSequence;
}
