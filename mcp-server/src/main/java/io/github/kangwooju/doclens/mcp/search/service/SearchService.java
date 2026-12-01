package io.github.kangwooju.doclens.mcp.search.service;

import java.sql.SQLException;
import java.util.List;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkHit;
import io.github.kangwooju.doclens.mcp.search.dto.SectionHit;
import io.github.kangwooju.doclens.mcp.search.repository.ChunkSearchRepository;
import io.github.kangwooju.doclens.mcp.search.repository.SectionTreeRepository;
import lombok.RequiredArgsConstructor;

/** 설치 Pack 하나의 청크 후보 검색과 절 트리 조회 */
@Service
@RequiredArgsConstructor
public class SearchService {

    /** 후보 최대 개수 */
    public static final int CANDIDATE_CAP = 50;

    private final ChunkSearchRepository chunkSearchRepository;

    private final SectionTreeRepository sectionTreeRepository;

    /** 공개 스냅숏의 Pack 하나에서 정렬된 청크 후보, 최대 CANDIDATE_CAP개 */
    public List<ChunkHit> candidates(
            PackSnapshot snapshot,
            InstalledPack pack,
            String query,
            List<String> documentTypes
    ) {

        try {
            return snapshot
                    .read(
                            pack,
                            connection -> chunkSearchRepository
                                    .find(
                                            connection,
                                            query,
                                            documentTypes,
                                            CANDIDATE_CAP
                                    )
                    );
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "search failed in pack " + pack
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
}
