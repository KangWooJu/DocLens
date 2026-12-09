package io.github.kangwooju.doclens.maintenance.entity;

import java.util.UUID;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * scheduler.runs 읽기 전용 매핑, 다른 스키마 표라 collector job은 ID 값으로만 가리킴
 */
@Entity
@Immutable
@Table(
        schema = "scheduler",
        name = "runs"
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SchedulerRun {

    @Id
    @Column(name = "run_id")
    private UUID runId;

    @Column(name = "state")
    private String state;

    @Column(name = "collector_job_id")
    private UUID collectorJobId;
}
