package io.github.kangwooju.doclens.mcp.search.dto;

/** 벡터 이웃 하나의 청크 rowid와 질의와의 코사인 */
public record VectorNeighbor(
        long rowid,
        double score
) {
}
