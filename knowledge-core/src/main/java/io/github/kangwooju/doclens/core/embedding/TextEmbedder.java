package io.github.kangwooju.doclens.core.embedding;

import java.util.List;

import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;

/**
 * 텍스트 임베딩 모듈
 * 토크나이저, 접두어, 잘림, 런타임 세션, pooling, 정규화, 유한값 검사는 구현 안에 숨김
 */
public interface TextEmbedder {

    /** selftest 질의 원문, 접두어는 구현이 붙임 */
    String SELFTEST_QUERY = "DocLens selftest";

    /** 모델 계약과 modelKey */
    EmbeddingContract contract();

    /** 역할 접두어를 붙인 입력별 임베딩, 입력 순서 그대로, 실패면 EmbeddingException */
    List<Embedding> embed(
            List<String> texts,
            EmbeddingRole role
    );
}
