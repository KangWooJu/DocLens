package io.github.kangwooju.doclens.pipeline.embed.repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.pipeline.embed.dto.ChunkVector;
import lombok.RequiredArgsConstructor;

/**
 * pipeline.chunk_vectors SQL, 벡터는 float4 배열로 바인딩해 pipeline.vector로 변환
 * 연산자와 타입은 스키마를 한정해 search_path에 기대지 않음
 */
@Repository
@RequiredArgsConstructor
public class ChunkVectorRepository {

    // 벡터 cursor가 한 번에 가져오는 행 수
    private static final int FETCH_SIZE = 256;

    private final JdbcClient jdbcClient;

    /** 청크 벡터 여러 행, 호출자의 트랜잭션 하나 안에서 */
    public void insert(
            UUID buildId,
            List<ChunkVector> vectors
    ) {

        for (ChunkVector vector : vectors) {
            jdbcClient
                    .sql("""
                            INSERT INTO pipeline.chunk_vectors (build_id, document_id, chunk_id, token_count, embedding)
                            VALUES (?, ?, ?, ?, CAST(CAST(? AS real[]) AS pipeline.vector))
                            """)
                    .params(
                            buildId,
                            vector
                                    .documentId(),
                            vector
                                    .chunkId(),
                            vector
                                    .tokenCount(),
                            vector
                                    .vector()
                    )
                    .update();
        }
    }

    /** Build의 벡터를 chunkId 순 cursor로 하나씩 넘김, 호출자의 트랜잭션 안에서만 흘려 읽음 */
    public void stream(
            UUID buildId,
            Consumer<ChunkVector> consumer
    ) {

        jdbcClient
                .sql("SELECT chunk_id, document_id, token_count, CAST(embedding AS real[]) AS embedding FROM pipeline.chunk_vectors WHERE build_id = ? ORDER BY chunk_id")
                .param(buildId)
                .withFetchSize(FETCH_SIZE)
                .query(rs -> {
                    consumer
                            .accept(vector(rs));
                });
    }

    /** 질의 벡터와 내적이 큰 순(같으면 chunkId 순) 정확 검색 chunkId, 인덱스 없이 전체 비교 */
    public List<String> nearest(
            UUID buildId,
            float[] query,
            int limit
    ) {

        return jdbcClient
                .sql("""
                        SELECT chunk_id FROM pipeline.chunk_vectors
                        WHERE build_id = ?
                        ORDER BY embedding OPERATOR(pipeline.<#>) CAST(CAST(? AS real[]) AS pipeline.vector), chunk_id
                        LIMIT ?
                        """)
                .params(
                        buildId,
                        query,
                        limit
                )
                .query(String.class)
                .list();
    }

    // 현재 행의 청크 벡터
    private static ChunkVector vector(ResultSet rs) throws SQLException {

        Array array = rs
                .getArray("embedding");
        Float[] boxed = (Float[]) array
                .getArray();
        float[] values = new float[boxed.length];

        for (int index = 0; index < boxed.length; index++) {
            values[index] = boxed[index];
        }

        array
                .free();

        return new ChunkVector(
                rs
                        .getString("chunk_id"),
                rs
                        .getString("document_id"),
                rs
                        .getInt("token_count"),
                values
        );
    }
}
