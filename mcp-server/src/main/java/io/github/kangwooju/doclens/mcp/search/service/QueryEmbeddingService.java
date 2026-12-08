package io.github.kangwooju.doclens.mcp.search.service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.exception.EmbeddingException;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingFailure;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.core.pack.dto.PackEmbedding;
import io.github.kangwooju.doclens.embedding.onnx.OnnxTextEmbedder;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.dto.PackSearch;
import io.github.kangwooju.doclens.mcp.search.dto.PackSearchStatus;
import io.github.kangwooju.doclens.mcp.search.dto.Retrieval;
import io.github.kangwooju.doclens.mcp.search.dto.SearchPlan;
import io.github.kangwooju.doclens.mcp.search.dto.SearchProperties;
import io.github.kangwooju.doclens.mcp.search.dto.SearchState;
import io.github.kangwooju.doclens.mcp.search.dto.SearchStatus;
import io.github.kangwooju.doclens.mcp.search.dto.VectorQuery;
import io.github.kangwooju.doclens.mcp.search.store.PackVectorStore;
import io.github.kangwooju.doclens.mcp.search.type.SearchFallback;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 질의 임베딩 모델 적재와 Pack별 검색 방식 결정
 * 적재, 질의 임베딩, 닫기는 같은 잠금 안에서 차례로 실행
 * 적재 실패와 계약 불일치는 예외 대신 Pack별 BM25 사유로 기록
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QueryEmbeddingService implements AutoCloseable {

    // 질의 임베딩 세션 스레드 수
    private static final int THREADS = 2;

    private final SearchProperties searchProperties;

    private final PackVectorStore packVectorStore;

    // 적재한 모델, 적재 전이나 실패, 닫힘이면 null, 값 변경은 이 객체 잠금 안에서만
    private final AtomicReference<OnnxTextEmbedder> embedder = new AtomicReference<>();

    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * 모델을 한 번 적재하고 스냅숏 Pack마다 검색 방식을 정해 벡터를 메모리에 올림
     * BM25 요청이거나 닫힌 뒤면 아무것도 하지 않음, 예외를 밖으로 던지지 않음
     */
    public synchronized void prepare(PackSnapshot snapshot) {

        SearchMode requested = searchProperties
                .mode();

        if (requested == SearchMode.BM25 || closed
                .get()) {
            return;
        }

        try {
            long started = System
                    .nanoTime();
            SearchFallback modelFailure = hasVectors(snapshot)
                    ? load()
                    : SearchFallback.PACK_HAS_NO_VECTORS;
            long loadMs = (System
                    .nanoTime() - started) / 1_000_000;
            Map<InstalledPack, PackSearch> packs = new LinkedHashMap<>();

            for (InstalledPack pack : snapshot
                    .installed()) {
                packs
                        .put(
                                pack,
                                packSearch(
                                        snapshot,
                                        pack,
                                        requested,
                                        modelFailure
                                )
                        );
            }

            packVectorStore
                    .replace(new SearchState(
                            requested,
                            embedder
                                    .get() == null
                                            ? null
                                            : contract()
                                                    .modelKey(),
                            loadMs,
                            packs
                    ));
            log
                    .info(
                            "search mode {} prepared in {} ms: {}",
                            requested
                                    .wireValue(),
                            loadMs,
                            packs
                                    .values()
                                    .stream()
                                    .map(search -> search
                                            .effective()
                                            .wireValue() + (search
                                                    .reason() == null
                                                            ? ""
                                                            : "/" + search
                                                                    .reason()))
                                    .toList()
                    );
        } catch (Exception | LinkageError exception) {
            log
                    .error(
                            "search preparation failed, answering with bm25",
                            exception
                    );
            packVectorStore
                    .replace(SearchState
                            .pending(requested));
        }
    }

    /** Pack 하나의 검색 방식과 질의 벡터, 질의 임베딩이 실패하면 그 질의만 BM25 */
    public synchronized SearchPlan plan(
            InstalledPack pack,
            String query
    ) {

        SearchMode requested = searchProperties
                .mode();

        if (requested == SearchMode.BM25) {
            return new SearchPlan(
                    null,
                    null
            );
        }

        PackSearch search = packVectorStore
                .pack(pack);

        if (search == null) {
            return fallback(
                    requested,
                    SearchFallback.MODEL_UNAVAILABLE
            );
        }

        if (search
                .effective() == SearchMode.BM25) {
            return fallback(
                    requested,
                    search
                            .reason()
            );
        }

        float[] vector = embed(query);

        if (vector == null) {
            return fallback(
                    requested,
                    SearchFallback.MODEL_UNAVAILABLE
            );
        }

        return new SearchPlan(
                new Retrieval(
                        requested
                                .wireValue(),
                        search
                                .effective()
                                .wireValue(),
                        null
                ),
                new VectorQuery(
                        search
                                .effective(),
                        vector
                )
        );
    }

    /** get_status search 칸, BM25 요청이거나 준비한 Pack이 없으면(설치 전) null */
    public SearchStatus status() {

        SearchState state = packVectorStore
                .state();

        if (state
                .requested() == SearchMode.BM25 || state
                        .packs()
                        .isEmpty()) {
            return null;
        }

        return new SearchStatus(
                state
                        .requested()
                        .wireValue(),
                state
                        .modelKey(),
                state
                        .modelLoadMs(),
                state
                        .packs()
                        .entrySet()
                        .stream()
                        .sorted(Comparator
                                .comparing((Map.Entry<InstalledPack, PackSearch> entry) -> entry
                                        .getKey()
                                        .packId())
                                .thenComparing(entry -> entry
                                        .getKey()
                                        .buildId()))
                        .map(entry -> new PackSearchStatus(
                                entry
                                        .getKey()
                                        .buildId(),
                                entry
                                        .getValue()
                                        .effective()
                                        .wireValue(),
                                entry
                                        .getValue()
                                        .reason() == null
                                                ? null
                                                : entry
                                                        .getValue()
                                                        .reason()
                                                        .name(),
                                entry
                                        .getValue()
                                        .modelKey()
                        ))
                        .toList()
        );
    }

    /** 새 질의 임베딩을 막고 세션 닫기, 진행 중 임베딩은 잠금으로 끝난 뒤 닫음 */
    @Override
    public synchronized void close() {

        closed
                .set(true);
        OnnxTextEmbedder loaded = embedder
                .getAndSet(null);

        if (loaded != null) {
            loaded
                    .close();
        }
    }

    // 모델 적재, 이미 적재했으면 그대로, 실패면 BM25 사유
    private SearchFallback load() {

        if (embedder
                .get() != null) {
            return null;
        }

        try {
            embedder
                    .set(OnnxTextEmbedder
                            .open(
                                    contract(),
                                    searchProperties
                                            .modelDir(),
                                    searchProperties
                                            .cacheRoot(),
                                    THREADS
                            ));

            return null;
        } catch (EmbeddingException exception) {
            log
                    .warn(
                            "search model {} not loaded from {}: {}",
                            exception
                                    .failure(),
                            searchProperties
                                    .modelDir(),
                            exception
                                    .getMessage()
                    );

            return fallback(exception
                    .failure());
        } catch (Exception | LinkageError exception) {
            log
                    .warn(
                            "search model not loaded from {}",
                            searchProperties
                                    .modelDir(),
                            exception
                    );

            return SearchFallback.MODEL_UNAVAILABLE;
        }
    }

    // 벡터 Pack 존재 여부, 하나도 없으면 모델 적재(hash 검사와 네이티브 적재)를 건너뜀
    private static boolean hasVectors(PackSnapshot snapshot) {

        return snapshot
                .installed()
                .stream()
                .anyMatch(pack -> snapshot
                        .embedding(pack) != null);
    }

    // Pack 하나의 검색 방식, 벡터 Pack이고 모델과 계약이 같으면 벡터를 올림
    private PackSearch packSearch(
            PackSnapshot snapshot,
            InstalledPack pack,
            SearchMode requested,
            SearchFallback modelFailure
    ) {

        PackEmbedding embedding = snapshot
                .embedding(pack);

        if (embedding == null) {
            return bm25(
                    SearchFallback.PACK_HAS_NO_VECTORS,
                    null
            );
        }

        String packKey = embedding
                .modelKey();

        if (modelFailure != null) {
            return bm25(
                    modelFailure,
                    packKey
            );
        }

        if (!packKey
                .equals(contract()
                        .modelKey())) {
            return bm25(
                    SearchFallback.MODEL_MISMATCH,
                    packKey
            );
        }

        try {
            return new PackSearch(
                    requested,
                    null,
                    packKey,
                    snapshot
                            .vectors(pack)
            );
        } catch (Exception exception) {
            log
                    .warn(
                            "cannot load vectors of {} {}",
                            pack
                                    .packId(),
                            pack
                                    .buildId(),
                            exception
                    );

            return bm25(
                    SearchFallback.MODEL_UNAVAILABLE,
                    packKey
            );
        }
    }

    // 질의 하나의 벡터, 모델이 없거나 실패면 null
    private float[] embed(String query) {

        OnnxTextEmbedder loaded = embedder
                .get();

        if (loaded == null) {
            return null;
        }

        try {
            return loaded
                    .embed(
                            List
                                    .of(query),
                            EmbeddingRole.QUERY
                    )
                    .getFirst()
                    .vector();
        } catch (RuntimeException exception) {
            log
                    .warn(
                            "query embedding failed, answering with bm25: {}",
                            exception
                                    .getMessage()
                    );

            return null;
        }
    }

    // 주입받은 모델 계약
    private EmbeddingContract contract() {

        return searchProperties
                .contract();
    }

    // BM25로 답하는 Pack 검색 방식
    private static PackSearch bm25(
            SearchFallback reason,
            String modelKey
    ) {

        return new PackSearch(
                SearchMode.BM25,
                reason,
                modelKey,
                null
        );
    }

    // BM25로 답하는 검색 방식 결정
    private static SearchPlan fallback(
            SearchMode requested,
            SearchFallback reason
    ) {

        return new SearchPlan(
                new Retrieval(
                        requested
                                .wireValue(),
                        SearchMode.BM25
                                .wireValue(),
                        reason
                                .name()
                ),
                null
        );
    }

    // 임베딩 실패 종류의 BM25 사유, 출력 이상은 MODEL_UNAVAILABLE
    private static SearchFallback fallback(EmbeddingFailure failure) {

        if (failure == EmbeddingFailure.MODEL_NOT_INSTALLED) {
            return SearchFallback.MODEL_NOT_INSTALLED;
        }

        if (failure == EmbeddingFailure.MODEL_MISMATCH) {
            return SearchFallback.MODEL_MISMATCH;
        }

        return SearchFallback.MODEL_UNAVAILABLE;
    }
}
