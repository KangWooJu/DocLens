package io.github.kangwooju.doclens.mcp.search.facade;

import java.util.List;
import java.util.stream.IntStream;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.global.response.exception.InvalidToolInputException;
import io.github.kangwooju.doclens.mcp.global.response.exception.ToolFailureException;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.dto.ResolvedPack;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkHit;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkResult;
import io.github.kangwooju.doclens.mcp.search.dto.SearchPage;
import io.github.kangwooju.doclens.mcp.search.dto.SearchPlan;
import io.github.kangwooju.doclens.mcp.search.dto.SearchRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SectionHit;
import io.github.kangwooju.doclens.mcp.search.dto.SectionPage;
import io.github.kangwooju.doclens.mcp.search.dto.SectionRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SectionResult;
import io.github.kangwooju.doclens.mcp.search.service.QueryEmbeddingService;
import io.github.kangwooju.doclens.mcp.search.service.SearchService;
import lombok.RequiredArgsConstructor;

/** 문서 검색과 절 트리 조회 Facade */
@Component
@RequiredArgsConstructor
public class SearchFacade {

    private final InstalledPackService installedPackService;

    private final SearchService searchService;

    private final QueryEmbeddingService queryEmbeddingService;

    /**
     * 요청한 프로젝트와 버전의 Pack 검색, 스냅숏 공개를 기다린 뒤에도 없거나 설치 Pack이 없으면 NOT_READY, 맞는 Pack이 없으면 NOT_FOUND
     * 검색 방식은 DOCLENS_SEARCH_MODE와 그 Pack의 벡터 상태로 정함
     */
    public SearchPage search(SearchRequest request) {

        InstalledPack pack = pack(
                request
                        .project(),
                request
                        .exactVersion(),
                request
                        .buildId()
        );
        SearchPlan plan = queryEmbeddingService
                .plan(
                        pack,
                        request
                                .query()
                );
        PackSnapshot snapshot = installedPackService
                .snapshot();
        List<ChunkHit> ranked = searchService
                .candidates(
                        snapshot,
                        pack,
                        request
                                .query(),
                        request
                                .documentTypes(),
                        plan
                                .vectorQuery()
                )
                .stream()
                .limit(request
                        .topK())
                .toList();
        List<ChunkHit> intros = searchService
                .parentIntros(
                        snapshot,
                        pack,
                        ranked
                );

        return new SearchPage(
                installedPackService
                        .readiness(),
                ResolvedPack
                        .from(pack),
                results(
                        ranked,
                        1,
                        pack
                ),
                results(
                        intros,
                        ranked
                                .size() + 1,
                        pack
                ),
                plan
                        .retrieval()
        );
    }

    // firstRank부터 순위를 매긴 결과 목록
    private static List<ChunkResult> results(
            List<ChunkHit> hits,
            int firstRank,
            InstalledPack pack
    ) {

        return IntStream
                .range(
                        0,
                        hits
                                .size()
                )
                .mapToObj(index -> ChunkResult
                        .from(
                                hits
                                        .get(index),
                                firstRank + index,
                                pack
                        ))
                .toList();
    }

    /**
     * 요청한 절과 하위 절 전체(절 ordinal 순), fromOrdinal이 있으면 그 ordinal 이상인 절만
     * Pack 고르기는 search와 같고, 없는 절은 NOT_FOUND, 하위 트리에 없는 fromOrdinal은 INVALID_INPUT
     */
    public SectionPage section(SectionRequest request) {

        InstalledPack pack = pack(
                request
                        .project(),
                request
                        .exactVersion(),
                request
                        .buildId()
        );
        List<SectionHit> tree = searchService
                .sectionTree(
                        installedPackService
                                .snapshot(),
                        pack,
                        request
                                .sectionId()
                );

        if (tree
                .isEmpty()) {
            throw new ToolFailureException(ToolErrorCode.NOT_FOUND);
        }

        Integer fromOrdinal = request
                .fromOrdinal();

        if (fromOrdinal != null && tree
                .stream()
                .noneMatch(hit -> hit
                        .ordinal() == fromOrdinal)) {
            throw new InvalidToolInputException("fromOrdinal is not in the section tree");
        }

        List<SectionResult> sections = tree
                .stream()
                .filter(hit -> fromOrdinal == null || hit
                        .ordinal() >= fromOrdinal)
                .map(hit -> SectionResult
                        .from(
                                hit,
                                pack
                        ))
                .toList();

        return new SectionPage(
                installedPackService
                        .readiness(),
                ResolvedPack
                        .from(pack),
                sections
        );
    }

    // 프로젝트와 버전으로 고른 설치 Pack, 설치 Pack이 없으면 NOT_READY, 맞는 Pack이 없으면 NOT_FOUND
    private InstalledPack pack(
            String project,
            String exactVersion,
            String buildId
    ) {

        if (installedPackService
                .installed()
                .isEmpty()) {
            throw new ToolFailureException(ToolErrorCode.NOT_READY);
        }

        return installedPackService
                .resolve(
                        project,
                        exactVersion,
                        buildId
                )
                .orElseThrow(() -> new ToolFailureException(ToolErrorCode.NOT_FOUND));
    }
}
