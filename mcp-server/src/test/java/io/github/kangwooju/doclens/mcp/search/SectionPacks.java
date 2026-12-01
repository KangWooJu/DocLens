package io.github.kangwooju.doclens.mcp.search;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

import io.github.kangwooju.doclens.core.pack.dto.CodeVariant;
import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.core.pack.dto.PackMeta;
import io.github.kangwooju.doclens.core.pack.dto.PackSection;
import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.writer.PackWriter;

/**
 * 절 트리가 있는 시험용 Pack 생성과 캐시 설치 도우미
 * ID는 키의 SHA-256으로 고정, TestPacks와 같은 packId와 버전
 */
public final class SectionPacks {

    /** 설치 Pack의 buildId */
    public static final String BUILD_ID = "11111111-1111-4111-8111-111111111111";

    // 정적 도우미 전용
    private SectionPacks() {
    }

    /** 문서 목록의 Pack 생성과 cacheRoot 아래 설치, 설치 파일 경로 반환 */
    public static Path install(
            Path cacheRoot,
            List<PackDocument> documents
    ) {

        PackMeta meta = TestPacks
                .meta(BUILD_ID);

        try {
            Path work = Files
                    .createTempDirectory("doclens-section-pack");
            PackWriteResult written;

            try (PackWriter writer = PackWriter
                    .create(
                            work
                                    .resolve("test.pack"),
                            meta
                    )) {
                documents
                        .stream()
                        .sorted(Comparator
                                .comparing(PackDocument::documentId))
                        .forEach(writer::add);
                written = writer
                        .finish();
            }

            Path target = cacheRoot
                    .resolve("packs")
                    .resolve(meta
                            .packId())
                    .resolve(meta
                            .buildId())
                    .resolve(written
                            .checksum()
                            .substring("sha256:"
                                    .length()) + ".pack");
            Files
                    .createDirectories(target
                            .getParent());

            return Files
                    .move(
                            written
                                    .path(),
                            target
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 키로 ID를 만든 reference 문서 */
    public static PackDocument document(
            String key,
            List<PackSection> sections
    ) {

        return new PackDocument(
                TestPacks
                        .id("document:" + key),
                "https://docs.spring.io/spring-boot/" + key + ".html",
                key,
                DocumentType.REFERENCE,
                TestPacks.VERSION,
                TestPacks
                        .id("source-snapshot"),
                TestPacks
                        .id("raw:" + key),
                "{}",
                sections
        );
    }

    /** 키로 ID를 만든 절, parentKey가 null이면 뿌리 절 */
    public static PackSection section(
            String key,
            String parentKey,
            int ordinal,
            List<PackChunk> chunks
    ) {

        return new PackSection(
                sectionId(key),
                parentKey == null
                        ? null
                        : sectionId(parentKey),
                key,
                List
                        .of(key),
                ordinal,
                chunks
        );
    }

    /** 코드 변형 없는 청크 */
    public static PackChunk chunk(
            String key,
            int ordinal,
            String content
    ) {

        return chunk(
                key,
                ordinal,
                content,
                List
                        .of()
        );
    }

    /** 코드 변형이 있는 청크 */
    public static PackChunk chunk(
            String key,
            int ordinal,
            String content,
            List<CodeVariant> codeVariants
    ) {

        return new PackChunk(
                chunkId(
                        key,
                        ordinal
                ),
                ordinal,
                content,
                key,
                "[]",
                "[{\"blockId\":\"block-" + key + "-" + ordinal + "\"}]",
                codeVariants,
                List
                        .of(),
                List
                        .of()
        );
    }

    /** 키의 절 ID */
    public static String sectionId(String key) {

        return TestPacks
                .id("section:" + key);
    }

    /** 키와 순서의 청크 ID */
    public static String chunkId(
            String key,
            int ordinal
    ) {

        return TestPacks
                .id("chunk:" + key + ":" + ordinal);
    }
}
