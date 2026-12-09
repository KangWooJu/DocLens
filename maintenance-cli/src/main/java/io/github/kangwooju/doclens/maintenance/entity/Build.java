package io.github.kangwooju.doclens.maintenance.entity;

import java.time.Instant;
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
 * pipeline.builds 읽기 전용 매핑, status 보고에 쓰는 열만
 */
@Entity
@Immutable
@Table(
        schema = "pipeline",
        name = "builds"
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Build {

    @Id
    @Column(name = "build_id")
    private UUID buildId;

    @Column(name = "pack_id")
    private String packId;

    @Column(name = "status")
    private String status;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "publication_sequence")
    private Long publicationSequence;

    @Column(name = "published_at")
    private Instant publishedAt;
}
