package io.github.kangwooju.doclens.maintenance.entity;

import java.io.Serializable;
import java.util.UUID;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * pipeline.verified_stage_results 읽기 전용 매핑, 키는 Build와 단계
 */
@Entity
@Immutable
@IdClass(StageResult.Key.class)
@Table(
        schema = "pipeline",
        name = "verified_stage_results"
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StageResult {

    @Id
    @Column(name = "build_id")
    private UUID buildId;

    @Id
    @Column(name = "stage")
    private String stage;

    @Column(name = "item_count")
    private int itemCount;

    /**
     * 복합 키
     */
    public record Key(
            UUID buildId,
            String stage
    ) implements Serializable {
    }
}
