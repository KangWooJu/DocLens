package io.github.kangwooju.doclens.mcp.search.service;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.core.pack.dto.PackVectors;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkHit;
import io.github.kangwooju.doclens.mcp.search.dto.PackSearch;
import io.github.kangwooju.doclens.mcp.search.dto.SectionHit;
import io.github.kangwooju.doclens.mcp.search.dto.VectorNeighbor;
import io.github.kangwooju.doclens.mcp.search.dto.VectorQuery;
import io.github.kangwooju.doclens.mcp.search.repository.ChunkSearchRepository;
import io.github.kangwooju.doclens.mcp.search.repository.SectionTreeRepository;
import io.github.kangwooju.doclens.mcp.search.store.PackVectorStore;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;
import lombok.RequiredArgsConstructor;

/** 설치 Pack 하나의 청크 후보 검색(BM25, 벡터, 융합)과 절 트리 조회 */
@Service
@RequiredArgsConstructor
public class SearchService {

    /** 후보 최대 개수 */
    public static final int CANDIDATE_CAP = 50;

    /** 검색 순위가 아니라 부모 도입부로 붙인 행의 검색 방식 */
    public static final String PARENT_INTRO = "PARENT_INTRO";

    // 부모 도입부를 붙이는 최소 하위 절 수
    private static final int MIN_SIBLINGS = 2;

    // RRF 순위 상수
    private static final int RRF_K = 60;

    private final ChunkSearchRepository chunkSearchRepository;

    private final SectionTreeRepository sectionTreeRepository;

    private final PackVectorStore packVectorStore;

    /**
     * 공개 스냅숏의 Pack 하나에서 정렬된 청크 후보, 최대 CANDIDATE_CAP개
     * queryVector가 null이면 BM25 순서 그대로, 있으면 정확 식별자 행을 맨 앞에 두고
     * VECTOR는 코사인 순, HYBRID는 BM25 목록과 벡터 목록의 RRF(k = 60) 순, 동점은 chunkId 순
     */
    public List<ChunkHit> candidates(
            PackSnapshot snapshot,
            InstalledPack pack,
            String query,
            List<String> documentTypes,
            VectorQuery queryVector
    ) {

        try {
            return snapshot
                    .read(
                            pack,
                            connection -> {
                                List<ChunkHit> lexical = chunkSearchRepository
                                        .find(
                                                connection,
                                                query,
                                                documentTypes,
                                                CANDIDATE_CAP
                                        );
                                PackSearch search = queryVector == null
                                        ? null
                                        : packVectorStore
                                                .pack(pack);

                                if (search == null || search
                                        .vectors() == null) {
                                    return lexical;
                                }

                                return fuse(
                                        connection,
                                        lexical,
                                        nearest(
                                                search
                                                        .vectors(),
                                                queryVector
                                                        .vector(),
                                                documentTypes,
                                                CANDIDATE_CAP + exactCount(lexical)
                                        ),
                                        queryVector
                                                .mode()
                                );
                            }
                    );
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "search failed in pack " + pack
                            .packId(),
                    exception
            );
        }
    }

    /**
     * 하위 절이 MIN_SIBLINGS개 이상 나왔고 자신은 결과에 없는 부모 절의 첫 청크, 그 하위 절이 처음 나온 순서
     * 순위를 매기지 않은 행이라 점수는 null, 식별자 일치는 false
     * 하위 절끼리 자리를 채워 전제 조건이 적힌 도입부가 결과에서 밀리는 경우 대응
     */
    public List<ChunkHit> parentIntros(
            PackSnapshot snapshot,
            InstalledPack pack,
            List<ChunkHit> shown
    ) {

        Map<String, Set<String>> children = new LinkedHashMap<>();

        shown
                .stream()
                .filter(hit -> hit
                        .parentSectionId() != null)
                .forEach(hit -> children
                        .computeIfAbsent(
                                hit
                                        .parentSectionId(),
                                parent -> new HashSet<>()
                        )
                        .add(hit
                                .sectionId()));
        shown
                .forEach(hit -> children
                        .remove(hit
                                .sectionId()));

        List<String> parents = children
                .entrySet()
                .stream()
                .filter(entry -> entry
                        .getValue()
                        .size() >= MIN_SIBLINGS)
                .map(Map.Entry::getKey)
                .toList();

        if (parents
                .isEmpty()) {
            return List
                    .of();
        }

        try {
            return snapshot
                    .read(
                            pack,
                            connection -> chunkSearchRepository
                                    .findFirstChunks(
                                            connection,
                                            parents
                                    )
                    )
                    .stream()
                    .map(hit -> hit
                            .ranked(
                                    null,
                                    null,
                                    PARENT_INTRO
                            ))
                    .toList();
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "parent section read failed in pack " + pack
                            .packId(),
                    exception
            );
        }
    }

    /** 공개 스냅숏의 Pack 하나에서 요청 절과 하위 절 전체(절 ordinal 순), 없는 절이면 빈 목록 */
    public List<SectionHit> sectionTree(
            PackSnapshot snapshot,
            InstalledPack pack,
            String sectionId
    ) {

        try {
            return snapshot
                    .read(
                            pack,
                            connection -> sectionTreeRepository
                                    .find(
                                            connection,
                                            sectionId
                                    )
                    );
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "section read failed in pack " + pack
                            .packId(),
                    exception
            );
        }
    }
    // 정확 식별자 행 다음에 벡터 순서나 RRF 순서의 나머지, 최대 CANDIDATE_CAP개
    private List<ChunkHit> fuse(
            Connection connection,
            List<ChunkHit> lexical,
            List<VectorNeighbor> neighbors,
            SearchMode mode
    ) throws SQLException {

        String retrievalMode = mode
                .name();
        List<ChunkHit> exact = lexical
                .stream()
                .filter(ChunkHit::exactIdentifierMatch)
                .map(hit -> hit
                        .ranked(
                                null,
                                null,
                                retrievalMode
                        ))
                .toList();
        Set<String> exactIds = exact
                .stream()
                .map(ChunkHit::chunkId)
                .collect(Collectors
                        .toSet());
        List<ChunkHit> found = chunkSearchRepository
                .findByRowids(
                        connection,
                        neighbors
                                .stream()
                                .map(VectorNeighbor::rowid)
                                .toList()
                );

        if (found
                .size() != neighbors
                        .size()) {
            throw new IllegalStateException("vector rows without chunks: " + (neighbors
                    .size() - found
                            .size()));
        }

        List<ChunkHit> vector = IntStream
                .range(
                        0,
                        found
                                .size()
                )
                .mapToObj(index -> found
                        .get(index)
                        .ranked(
                                neighbors
                                        .get(index)
                                        .score(),
                                null,
                                retrievalMode
                        ))
                .filter(hit -> !exactIds
                        .contains(hit
                                .chunkId()))
                .sorted(Comparator
                        .comparing(
                                ChunkHit::vectorScore,
                                Comparator
                                        .reverseOrder()
                        )
                        .thenComparing(ChunkHit::chunkId))
                .limit(CANDIDATE_CAP)
                .toList();
        List<ChunkHit> rest = mode == SearchMode.HYBRID
                ? rrf(
                        lexical
                                .stream()
                                .filter(hit -> !hit
                                        .exactIdentifierMatch())
                                .toList(),
                        vector,
                        retrievalMode
                )
                : vector;

        return Stream
                .concat(
                        exact
                                .stream(),
                        rest
                                .stream()
                )
                .limit(CANDIDATE_CAP)
                .toList();
    }

    // BM25 목록과 벡터 목록의 RRF 순서, 목록에 없으면 그 목록 몫은 0, 동점은 chunkId 순
    private static List<ChunkHit> rrf(
            List<ChunkHit> lexical,
            List<ChunkHit> vector,
            String retrievalMode
    ) {

        Map<String, Double> scores = new HashMap<>();
        Map<String, ChunkHit> hits = new LinkedHashMap<>();
        Map<String, Double> vectorScores = new HashMap<>();

        for (List<ChunkHit> ranking : List
                .of(
                        lexical,
                        vector
                )) {
            for (int index = 0; index < ranking
                    .size(); index++) {
                ChunkHit hit = ranking
                        .get(index);
                scores
                        .merge(
                                hit
                                        .chunkId(),
                                1.0 / (RRF_K + index + 1),
                                Double::sum
                        );
                hits
                        .putIfAbsent(
                                hit
                                        .chunkId(),
                                hit
                        );

                if (hit
                        .vectorScore() != null) {
                    vectorScores
                            .put(
                                    hit
                                            .chunkId(),
                                    hit
                                            .vectorScore()
                            );
                }
            }
        }

        return hits
                .values()
                .stream()
                .map(hit -> hit
                        .ranked(
                                vectorScores
                                        .get(hit
                                                .chunkId()),
                                scores
                                        .get(hit
                                                .chunkId()),
                                retrievalMode
                        ))
                .sorted(Comparator
                        .comparing(
                                ChunkHit::rrfScore,
                                Comparator
                                        .reverseOrder()
                        )
                        .thenComparing(ChunkHit::chunkId))
                .toList();
    }

    // 문서 유형 조건을 지킨 코사인 상위 limit개(정규화 벡터라 내적), 코사인 내림차순
    // 질의마다 전수 내적, 기준 4 지연을 넘으면 근사 인덱스 검토
    private static List<VectorNeighbor> nearest(
            PackVectors vectors,
            float[] query,
            List<String> documentTypes,
            int limit
    ) {

        Set<DocumentType> allowed = documentTypes
                .stream()
                .map(DocumentType::fromWireValue)
                .collect(Collectors
                        .toSet());
        int dimension = vectors
                .dimension();
        float[] values = vectors
                .vectors();
        PriorityQueue<VectorNeighbor> heap = new PriorityQueue<>(Comparator
                .comparingDouble(VectorNeighbor::score)
                .thenComparing(
                        VectorNeighbor::rowid,
                        Comparator
                                .reverseOrder()
                ));

        for (int index = 0; index < vectors
                .size(); index++) {
            if (!allowed
                    .isEmpty() && !allowed
                            .contains(vectors
                                    .documentTypes()[index])) {
                continue;
            }

            double score = 0;
            int offset = index * dimension;

            for (int component = 0; component < dimension; component++) {
                score += (double) values[offset + component] * query[component];
            }

            heap
                    .add(new VectorNeighbor(
                            vectors
                                    .chunkRowids()[index],
                            score
                    ));

            if (heap
                    .size() > limit) {
                heap
                        .poll();
            }
        }

        List<VectorNeighbor> nearest = new ArrayList<>(heap);
        nearest
                .sort(heap
                        .comparator()
                        .reversed());

        return nearest;
    }

    // 정확 식별자 행 수
    private static int exactCount(List<ChunkHit> lexical) {

        return (int) lexical
                .stream()
                .filter(ChunkHit::exactIdentifierMatch)
                .count();
    }
}
