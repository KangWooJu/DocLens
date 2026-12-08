package io.github.kangwooju.doclens.mcp.search.type;

/** 요청한 검색 방식 대신 BM25로 답한 사유 */
public enum SearchFallback {

    MODEL_NOT_INSTALLED,
    MODEL_MISMATCH,
    MODEL_UNAVAILABLE,
    PACK_HAS_NO_VECTORS
}
