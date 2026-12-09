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
 * collector.jobs 읽기 전용 매핑, 상태만
 */
@Entity
@Immutable
@Table(
        schema = "collector",
        name = "jobs"
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CollectorJob {

    @Id
    @Column(name = "job_id")
    private UUID jobId;

    @Column(name = "state")
    private String state;
}
