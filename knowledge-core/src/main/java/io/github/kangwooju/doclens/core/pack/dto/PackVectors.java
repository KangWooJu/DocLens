package io.github.kangwooju.doclens.core.pack.dto;

import io.github.kangwooju.doclens.core.pack.type.DocumentType;

/**
 * Pack 벡터 전체를 한 번에 올린 표
 * i번째 청크의 벡터는 vectors[i * dimension]부터 dimension개, chunkRowids는 오름차순
 */
public record PackVectors(
        int dimension,
        long[] chunkRowids,
        DocumentType[] documentTypes,
        float[] vectors
) {

    /** 벡터가 있는 청크 수 */
    public int size() {

        return chunkRowids.length;
    }
}
