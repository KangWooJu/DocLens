package io.github.kangwooju.doclens.mcp.search.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.mcp.search.converter.HeadingPathConverter;
import io.github.kangwooju.doclens.mcp.search.converter.SearchTermsConverter;
import io.github.kangwooju.doclens.mcp.search.converter.SourceMapConverter;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkHit;
import io.github.kangwooju.doclens.mcp.search.dto.SearchTerms;
import lombok.RequiredArgsConstructor;

/**
 * Pack 하나의 청크 후보 검색 SQL
 * BM25 결과와 식별자 일치 결과를 합친 뒤 식별자 일치, bm25 점수, chunkId 순 정렬
 * 본문, 문서, 섹션은 상한 안에 든 청크에만 붙임
 * 벡터로만 찾은 청크는 rowid로 같은 칸을 읽음
 */
@Repository
@RequiredArgsConstructor
public class ChunkSearchRepository {

    private final HeadingPathConverter headingPathConverter;

    private final SearchTermsConverter searchTermsConverter;

    private final SourceMapConverter sourceMapConverter;

    /** 정렬된 청크 후보, 최대 limit개 */
    public List<ChunkHit> find(
            Connection connection,
            String query,
            List<String> documentTypes,
            int limit
    ) throws SQLException {

        List<Object> parameters = new ArrayList<>();
        String sql = sql(
                searchTermsConverter
                        .toTerms(query),
                documentTypes,
                parameters
        );
        parameters
                .add(limit);

        try (PreparedStatement statement = connection
                .prepareStatement(sql)) {
            int count = parameters
                    .size();

            for (int index = 0; index < count; index++) {
                statement
                        .setObject(
                                index + 1,
                                parameters
                                        .get(index)
                        );
            }

            try (ResultSet rows = statement
                    .executeQuery()) {
                List<ChunkHit> hits = new ArrayList<>();

                while (rows
                        .next()) {
                    hits
                            .add(hit(rows));
                }

                return hits;
            }
        }
    }

    /** rowid 목록의 청크 행(검색 SQL과 같은 칸, 점수 없음, 식별자 불일치), 받은 rowid 순서, 없는 rowid는 빠짐 */
    public List<ChunkHit> findByRowids(
            Connection connection,
            List<Long> rowids
    ) throws SQLException {

        if (rowids
                .isEmpty()) {
            return List
                    .of();
        }

        String sql = "SELECT c.rowid AS chunk_rowid, c.chunk_id, c.document_id, c.section_id, c.content,"
                + " s.parent_section_id, d.url, d.applicability, d.exact_version, s.anchor, s.heading_path,"
                + " d.source_map_json AS document_source_map, c.source_map_json AS chunk_source_map,"
                + " NULL AS score, 0 AS exact_match"
                + " FROM chunks c"
                + " JOIN documents d ON d.document_id = c.document_id"
                + " JOIN sections s ON s.section_id = c.section_id"
                + " WHERE c.rowid IN (" + placeholders(rowids
                        .size()) + ")";

        try (PreparedStatement statement = connection
                .prepareStatement(sql)) {
            for (int index = 0; index < rowids
                    .size(); index++) {
                statement
                        .setLong(
                                index + 1,
                                rowids
                                        .get(index)
                        );
            }

            try (ResultSet rows = statement
                    .executeQuery()) {
                Map<Long, ChunkHit> byRowid = new HashMap<>();

                while (rows
                        .next()) {
                    byRowid
                            .put(
                                    rows
                                            .getLong("chunk_rowid"),
                                    hit(rows)
                            );
                }

                return rowids
                        .stream()
                        .map(byRowid::get)
                        .filter(Objects::nonNull)
                        .toList();
            }
        }
    }

    /** 절마다 첫 청크 행, 받은 절 순서, 청크가 없는 절은 빠짐 */
    public List<ChunkHit> findFirstChunks(
            Connection connection,
            List<String> sectionIds
    ) throws SQLException {

        List<Long> rowids = new ArrayList<>();

        try (PreparedStatement statement = connection
                .prepareStatement("SELECT rowid FROM chunks WHERE section_id = ? ORDER BY ordinal LIMIT 1")) {
            for (String sectionId : sectionIds) {
                statement
                        .setString(
                                1,
                                sectionId
                        );

                try (ResultSet rows = statement
                        .executeQuery()) {
                    if (rows
                            .next()) {
                        rowids
                                .add(rows
                                        .getLong(1));
                    }
                }
            }
        }

        return findByRowids(
                connection,
                rowids
        );
    }

    // 입력에 맞춘 검색 SQL과 순서대로 채운 바인딩 값
    private static String sql(
            SearchTerms terms,
            List<String> documentTypes,
            List<Object> parameters
    ) {

        String lexical = "SELECT NULL AS chunk_rowid, NULL AS score WHERE 0";

        if (terms
                .matchExpression() != null) {
            lexical = "SELECT rowid AS chunk_rowid, bm25(chunks_fts) AS score "
                    + "FROM chunks_fts WHERE chunks_fts MATCH ?";
            parameters
                    .add(terms
                            .matchExpression());
        }

        String exact = "SELECT NULL AS chunk_rowid WHERE 0";

        if (!terms
                .identifiers()
                .isEmpty()) {
            exact = "SELECT DISTINCT chunk_rowid FROM identifiers WHERE identifier IN ("
                    + placeholders(terms
                            .identifiers()
                            .size()) + ")";
            parameters
                    .addAll(terms
                            .identifiers());
        }

        String typeFilter = "";

        if (!documentTypes
                .isEmpty()) {
            typeFilter = " WHERE c.document_id IN (SELECT document_id FROM documents WHERE document_type IN ("
                    + placeholders(documentTypes
                            .size()) + "))";
            parameters
                    .addAll(documentTypes);
        }

        return "WITH lexical AS MATERIALIZED (" + lexical + "),"
                + " exact AS MATERIALIZED (" + exact + "),"
                + " hits AS (SELECT chunk_rowid FROM lexical UNION SELECT chunk_rowid FROM exact),"
                + " top AS MATERIALIZED (SELECT c.rowid AS chunk_rowid, c.chunk_id, l.score,"
                + " e.chunk_rowid IS NOT NULL AS exact_match"
                + " FROM hits h"
                + " JOIN chunks c ON c.rowid = h.chunk_rowid"
                + " LEFT JOIN lexical l ON l.chunk_rowid = h.chunk_rowid"
                + " LEFT JOIN exact e ON e.chunk_rowid = h.chunk_rowid"
                + typeFilter
                + " ORDER BY exact_match DESC, l.score IS NULL, l.score, c.chunk_id COLLATE BINARY"
                + " LIMIT ?)"
                + " SELECT c.chunk_id, c.document_id, c.section_id, c.content,"
                + " s.parent_section_id, d.url, d.applicability, d.exact_version, s.anchor, s.heading_path,"
                + " d.source_map_json AS document_source_map, c.source_map_json AS chunk_source_map,"
                + " t.score, t.exact_match"
                + " FROM top t"
                + " JOIN chunks c ON c.rowid = t.chunk_rowid"
                + " JOIN documents d ON d.document_id = c.document_id"
                + " JOIN sections s ON s.section_id = c.section_id"
                + " ORDER BY t.exact_match DESC, t.score IS NULL, t.score, t.chunk_id COLLATE BINARY";
    }

    // 결과 행 하나의 ChunkHit 변환
    private ChunkHit hit(ResultSet rows) throws SQLException {

        double score = rows
                .getDouble("score");
        Double lexicalScore = rows
                .wasNull()
                ? null
                : score;

        return new ChunkHit(
                rows
                        .getString("chunk_id"),
                rows
                        .getString("document_id"),
                rows
                        .getString("section_id"),
                rows
                        .getString("parent_section_id"),
                rows
                        .getString("content"),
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
                                rows
                                        .getString("chunk_source_map")
                        ),
                lexicalScore,
                rows
                        .getBoolean("exact_match"),
                null,
                null,
                "BM25"
        );
    }

    // 바인딩 자리 count개(`?, ?, ...`)
    private static String placeholders(int count) {

        return String
                .join(
                        ", ",
                        Collections
                                .nCopies(
                                        count,
                                        "?"
                                )
                );
    }
}
