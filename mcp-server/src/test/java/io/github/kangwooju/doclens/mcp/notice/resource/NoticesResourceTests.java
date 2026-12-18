package io.github.kangwooju.doclens.mcp.notice.resource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.notice.NoticePacks;
import io.github.kangwooju.doclens.mcp.notice.facade.NoticeFacade;
import io.github.kangwooju.doclens.mcp.notice.helper.NoticeMarkdownHelper;
import io.github.kangwooju.doclens.mcp.notice.repository.NoticeRepository;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceSpecification;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.Resource;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;

@DisplayName("Pack 출처 기록 resource")
class NoticesResourceTests {

    private static final String OLD_URI = "doclens://packs/" + NoticePacks.OLD_PACK_ID + "/" + NoticePacks.OLD_BUILD_ID + "/notices";

    private static final String NEW_URI = "doclens://packs/" + NoticePacks.NEW_PACK_ID + "/" + NoticePacks.NEW_BUILD_ID + "/notices";

    @TempDir
    Path cacheRoot;

    private InstalledPackService service;

    private NoticesResource resource;

    // 예전 Pack과 새 Pack을 설치한 공개 전 서비스와 resource
    @BeforeEach
    void setUp() {

        NoticePacks
                .install(cacheRoot);
        service = new InstalledPackService(
                new InstalledPackStore(
                        new CacheDirectory(cacheRoot),
                        PackInstalls.DEV
                ),
                new VersionOrderPolicy()
        );
        resource = new NoticesResource(new NoticeFacade(
                service,
                new NoticeRepository(),
                new NoticeMarkdownHelper()
        ));
    }

    // 열어 둔 Reader 닫기
    @AfterEach
    void tearDown() {

        service
                .close();
    }

    @Test
    @DisplayName("공개 전 빈 목록과 resource 없음 오류, 공개 뒤 설치 Pack마다 Markdown resource 하나")
    void listsOneResourcePerInstalledPack() {

        assertTrue(resource
                .resources()
                .isEmpty());
        assertThrows(
                McpError.class,
                () -> read(NEW_URI)
        );

        service
                .publish(service
                        .scan());

        List<Resource> listed = resource
                .resources()
                .stream()
                .map(SyncResourceSpecification::resource)
                .toList();

        assertEquals(
                List
                        .of(
                                OLD_URI,
                                NEW_URI
                        ),
                listed
                        .stream()
                        .map(Resource::uri)
                        .toList()
        );
        assertEquals(
                List
                        .of(
                                "Notices for spring-boot 4.0.0",
                                "Notices for spring-boot 4.1.2"
                        ),
                listed
                        .stream()
                        .map(Resource::title)
                        .toList()
        );
        assertTrue(listed
                .stream()
                .allMatch(item -> NoticesResource.MIME_TYPE
                        .equals(item
                                .mimeType())));
        assertEquals(
                NoticesResource.URI_TEMPLATE,
                resource
                        .template()
                        .resourceTemplate()
                        .uriTemplate()
        );
    }

    @Test
    @DisplayName("새 Pack의 NOTICE와 문서 복제 조건 문단, 변경 문구, 고지 문구, 원본 알림 개수와 경로, 라이선스 원문")
    void readsNewPackRecords() {

        service
                .publish(service
                        .scan());

        String markdown = read(NEW_URI);

        assertTrue(markdown
                .contains("```text\n" + NoticePacks.RENDERED_NOTICE + "```\n"));
        assertTrue(markdown
                .contains(NoticePacks.RENDERED_NOTICE + "```\n\nDocumentation copy terms (`docs/index.adoc`):\n\n```text\n" + NoticePacks.COPY_TERMS + "```\n"));
        assertTrue(markdown
                .contains("## Modifications\n\n" + NoticePacks.MODIFICATIONS));
        assertTrue(markdown
                .contains("## Disclaimer\n\n" + NoticePacks.DISCLAIMER));
        assertTrue(markdown
                .contains("- Commit: 634e6fd6bc2e475d745c0bdceb8e775864f7f2ec\n"));
        assertTrue(markdown
                .contains("2 groups, 3 files, 4 lines."));
        assertTrue(markdown
                .contains("- Group 1: 3 lines, 2 files\n  - `docs/a/Example.java`\n  - `docs/b/Example.kt`\n"));
        assertTrue(markdown
                .contains("- Group 2: 1 lines, 1 files\n  - `docs/c/run.sh`\n"));
        assertFalse(markdown
                .contains("Copyright 2012-present"));
        assertTrue(markdown
                .contains("### Apache-2.0\n\nsha256 `sha256:license`\n\n````text\n" + NoticePacks.LICENSE_TEXT + "````\n"));
        assertTrue(markdown
                .contains("`sha256:digest`"));
        assertFalse(markdown
                .contains("built before"));
    }

    @Test
    @DisplayName("출처 기록 키가 없는 예전 Pack의 안내 문장과 sourceAttribution")
    void readsOldPackGracefully() {

        service
                .publish(service
                        .scan());

        String markdown = read(OLD_URI);

        assertTrue(markdown
                .startsWith("# Notices for spring-boot 4.0.0\n"));
        assertTrue(markdown
                .contains("built before DocLens recorded source licenses"));
        assertTrue(markdown
                .contains("Source attribution: Spring documentation, Apache-2.0\n"));
        assertFalse(markdown
                .contains("## NOTICE"));
    }

    @Test
    @DisplayName("설치되지 않은 build와 틀에 맞지 않는 URI의 resource 없음 오류")
    void rejectsUnknownResources() {

        service
                .publish(service
                        .scan());

        McpError unknown = assertThrows(
                McpError.class,
                () -> read("doclens://packs/" + NoticePacks.NEW_PACK_ID + "/" + NoticePacks.OLD_BUILD_ID + "/notices")
        );

        assertEquals(
                McpSchema.ErrorCodes.RESOURCE_NOT_FOUND,
                unknown
                        .getJsonRpcError()
                        .code()
        );
        assertThrows(
                McpError.class,
                () -> read("doclens://packs/" + NoticePacks.NEW_PACK_ID + "/notices")
        );
    }

    @Test
    @DisplayName("읽을 수 없거나 형식이 다른 출처 기록 값의 빈 값 처리")
    void toleratesMalformedRecords() {

        InstalledPack pack = new InstalledPack(
                NoticePacks.NEW_PACK_ID,
                NoticePacks.NEW_BUILD_ID,
                TestPacks.PROJECT,
                "4.1.2",
                "sha256:test",
                null,
                Instant.EPOCH,
                List
                        .of()
        );
        String markdown = new NoticeMarkdownHelper()
                .render(
                        pack,
                        Map
                                .of(
                                        "sources",
                                        "[{\"project\":1,\"retainedNotices\":\"x\"},\"text\"]",
                                        "licenses",
                                        "{not json",
                                        "modifications",
                                        "[]"
                                )
                );

        assertTrue(markdown
                .contains("No NOTICE is recorded for this source version."));
        assertTrue(markdown
                .contains("## Modifications\n\nNot recorded."));
        assertTrue(markdown
                .contains("## Disclaimer\n\nNot recorded."));
        assertTrue(markdown
                .contains("0 groups, 0 files, 0 lines."));
    }

    // URI 하나를 읽은 Markdown 본문
    private String read(String uri) {

        ReadResourceRequest request = ReadResourceRequest
                .builder(uri)
                .build();
        List<SyncResourceSpecification> listed = resource
                .resources();
        McpSchema.ReadResourceResult result = resource
                .template()
                .readHandler()
                .apply(
                        null,
                        request
                );

        if (!listed
                .isEmpty()) {
            assertEquals(
                    result,
                    listed
                            .getFirst()
                            .readHandler()
                            .apply(
                                    null,
                                    request
                            )
            );
        }

        TextResourceContents contents = (TextResourceContents) result
                .contents()
                .getFirst();

        assertEquals(
                uri,
                contents
                        .uri()
        );
        assertEquals(
                NoticesResource.MIME_TYPE,
                contents
                        .mimeType()
        );

        return contents
                .text();
    }
}
