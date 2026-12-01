package io.github.kangwooju.doclens.mcp.search.service;

import java.sql.SQLException;
import java.util.List;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkHit;
import io.github.kangwooju.doclens.mcp.search.repository.ChunkSearchRepository;
import lombok.RequiredArgsConstructor;

/** 설치 Pack 하나의 청크 후보 검색 */
@Service
@RequiredArgsConstructor
public class SearchService {

    /** 후보 최대 개수 */
    public static final int CANDIDATE_CAP = 50;

    private final ChunkSearchRepository chunkSearchRepository;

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
}
