package io.github.kangwooju.doclens.pipeline.pack.dto;

/** 문서 하나의 PARSE와 CHUNK 산출물, chunk Step의 processor에서 writer로 */
public record ParsedArtifact(
        String documentId,
        ArtifactRow artifact
) {
}
