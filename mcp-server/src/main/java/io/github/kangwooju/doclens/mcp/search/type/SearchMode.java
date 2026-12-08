package io.github.kangwooju.doclens.mcp.search.type;

import java.util.Locale;

/** 검색 방식, 응답과 환경 변수에는 소문자 이름 */
public enum SearchMode {

    BM25,
    VECTOR,
    HYBRID;

    /** 응답과 환경 변수에 쓰는 소문자 이름 */
    public String wireValue() {

        return name()
                .toLowerCase(Locale.ROOT);
    }
}
