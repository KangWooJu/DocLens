package io.github.kangwooju.doclens.mcp.search.store;

import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.search.dto.PackSearch;
import io.github.kangwooju.doclens.mcp.search.dto.SearchProperties;
import io.github.kangwooju.doclens.mcp.search.dto.SearchState;

/** 메모리에 올린 Pack 벡터와 Pack별 검색 방식, 적재 Service가 쓰고 검색 Service가 읽음 */
@Component
public class PackVectorStore {

    private final AtomicReference<SearchState> state;

    /** 요청 검색 방식의 적재 전 상태로 시작 */
    public PackVectorStore(SearchProperties searchProperties) {

        state = new AtomicReference<>(SearchState
                .pending(searchProperties
                        .mode()));
    }

    /** 지금 상태 */
    public SearchState state() {

        return state
                .get();
    }

    /** Pack 하나의 검색 방식, 적재 전이거나 모르는 Pack이면 null */
    public PackSearch pack(InstalledPack pack) {

        return state
                .get()
                .packs()
                .get(pack);
    }

    /** 상태 통째 교체 */
    public void replace(SearchState newState) {

        state
                .set(newState);
    }
}
