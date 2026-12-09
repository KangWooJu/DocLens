package io.github.kangwooju.doclens.pipeline.embed.dto;

/** DONE 문서 청크 id 집합과 벡터 chunk_id 집합의 차이, 벡터가 없는 청크 수와 청크가 아닌 벡터 수 */
public record ChunkCoverage(
        int missing,
        int extra
) {

    /** 두 집합이 같은지 여부 */
    public boolean complete() {

        return missing == 0 && extra == 0;
    }
}
