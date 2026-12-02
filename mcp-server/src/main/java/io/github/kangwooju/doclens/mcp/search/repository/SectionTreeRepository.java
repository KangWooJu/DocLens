package io.github.kangwooju.doclens.mcp.search.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.mcp.search.converter.HeadingPathConverter;
import io.github.kangwooju.doclens.mcp.search.converter.SourceMapConverter;
import io.github.kangwooju.doclens.mcp.search.dto.SectionChunk;
import io.github.kangwooju.doclens.mcp.search.dto.SectionHit;
import lombok.RequiredArgsConstructor;

/**
 * Pack 하나의 절 트리 SQL
 * 요청 절과 parent_section_id로 이어진 같은 문서의 하위 절 전체를 절 ordinal 순으로, 절마다 청크를 청크 ordinal 순으로 읽기
 * 청크 본문은 코드 탭의 기본 변형만 담고 있어 code_variants는 읽지 않음
 */
@Repository
@RequiredArgsConstructor
public class SectionTreeRepository {

    private static final String TREE_SQL = "WITH RECURSIVE tree(section_id, document_id) AS ("
            + " SELECT section_id, document_id FROM sections WHERE section_id = ?"
            + " UNION"
            + " SELECT s.section_id, s.document_id FROM sections s"
            + " JOIN tree t ON s.parent_section_id = t.section_id AND s.document_id = t.document_id)"
            + " SELECT s.section_id, s.parent_section_id, s.document_id, s.ordinal, s.anchor, s.heading_path,"
            + " d.url, d.applicability, d.exact_version, d.source_map_json AS document_source_map"
            + " FROM tree t"
            + " JOIN sections s ON s.section_id = t.section_id"
            + " JOIN documents d ON d.document_id = s.document_id"
            + " ORDER BY s.ordinal";

    private static final String CHUNKS_SQL = "SELECT chunk_id, content, source_map_json"
            + " FROM chunks WHERE section_id = ? ORDER BY ordinal";

    private final HeadingPathConverter headingPathConverter;

    private final SourceMapConverter sourceMapConverter;

    /** 요청 절과 하위 절 전체(절 ordinal 순), 없는 절이면 빈 목록 */
    public List<SectionHit> find(
            Connection connection,
            String sectionId
    ) throws SQLException {

        try (PreparedStatement tree = connection
                .prepareStatement(TREE_SQL);
                PreparedStatement chunks = connection
                        .prepareStatement(CHUNKS_SQL)) {
            tree
                    .setString(
                            1,
                            sectionId
                    );

            try (ResultSet rows = tree
                    .executeQuery()) {
                List<SectionHit> sections = new ArrayList<>();

                while (rows
                        .next()) {
                    sections
                            .add(section(
                                    rows,
                                    chunks
                            ));
                }

                return sections;
            }
        }
    }

    // 절 행 하나와 그 청크의 SectionHit 변환
    private SectionHit section(
            ResultSet rows,
            PreparedStatement chunks
    ) throws SQLException {

        String sectionId = rows
                .getString("section_id");
        List<SectionChunk> sectionChunks = new ArrayList<>();
        List<String> chunkSourceMaps = new ArrayList<>();

        chunks
                .setString(
                        1,
                        sectionId
                );

        try (ResultSet chunkRows = chunks
                .executeQuery()) {
            while (chunkRows
                    .next()) {
                sectionChunks
                        .add(new SectionChunk(
                                chunkRows
                                        .getString("chunk_id"),
                                chunkRows
                                        .getString("content")
                        ));
                chunkSourceMaps
                        .add(chunkRows
                                .getString("source_map_json"));
            }
        }

        return new SectionHit(
                sectionId,
                rows
                        .getString("parent_section_id"),
                rows
                        .getString("document_id"),
                rows
                        .getInt("ordinal"),
                rows
                        .getString("url"),
                rows
                        .getString("applicability"),
                rows
                        .getString("exact_version"),
                rows
                        .getString("anchor"),
                headingPathConverter
                        .toList(rows
                                .getString("heading_path")),
                sourceMapConverter
                        .toSource(
                                rows
                                        .getString("document_source_map"),
                                chunkSourceMaps
                        ),
                sectionChunks
        );
    }
}
