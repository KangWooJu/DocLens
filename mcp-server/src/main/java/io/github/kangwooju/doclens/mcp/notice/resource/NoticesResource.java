package io.github.kangwooju.doclens.mcp.notice.resource;

import java.sql.SQLException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.notice.facade.NoticeFacade;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceSpecification;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceTemplateSpecification;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.Resource;
import io.modelcontextprotocol.spec.McpSchema.ResourceTemplate;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import lombok.RequiredArgsConstructor;

/**
 * 설치 Pack 출처 기록 MCP resource 진입부
 * URI 틀은 서버 시작 때, Pack마다의 resource는 스냅숏 공개 뒤 등록
 */
@Component
@RequiredArgsConstructor
public class NoticesResource {

    /** resource URI 틀 */
    public static final String URI_TEMPLATE = "doclens://packs/{packId}/{buildId}/notices";

    /** 본문 형식 */
    public static final String MIME_TYPE = "text/markdown";

    private static final Pattern URI = Pattern
            .compile("doclens://packs/([^/]+)/([^/]+)/notices");

    private static final String DESCRIPTION = "Licenses, NOTICE, retained source notices, modifications and disclaimer of an installed DocLens Pack.";

    private final NoticeFacade noticeFacade;

    /** URI 틀 등록 정보, 목록에 없는 설치 Pack도 읽기 가능 */
    public SyncResourceTemplateSpecification template() {

        return new SyncResourceTemplateSpecification(
                ResourceTemplate
                        .builder(
                                URI_TEMPLATE,
                                "doclens-pack-notices"
                        )
                        .title("DocLens Pack notices")
                        .description(DESCRIPTION)
                        .mimeType(MIME_TYPE)
                        .build(),
                (exchange, request) -> read(request)
        );
    }

    /** 공개된 스냅숏의 설치 Pack마다 하나씩 resource 등록 정보 */
    public List<SyncResourceSpecification> resources() {

        return noticeFacade
                .installed()
                .stream()
                .map(pack -> new SyncResourceSpecification(
                        resource(pack),
                        (exchange, request) -> read(request)
                ))
                .toList();
    }

    // 설치 Pack 하나의 resource 정보
    private static Resource resource(InstalledPack pack) {

        return Resource
                .builder(
                        "doclens://packs/" + pack
                                .packId() + "/" + pack
                                        .buildId() + "/notices",
                        pack
                                .packId() + "-" + pack
                                        .buildId() + "-notices"
                )
                .title("Notices for " + pack
                        .project() + " " + pack
                                .exactVersion())
                .description(DESCRIPTION)
                .mimeType(MIME_TYPE)
                .build();
    }

    // URI의 packId와 buildId로 찾은 Markdown, 맞는 설치 Pack이 없으면 resource 없음 오류
    private ReadResourceResult read(ReadResourceRequest request) {

        String uri = request
                .uri();
        Matcher matcher = URI
                .matcher(uri);

        if (!matcher
                .matches()) {
            throw McpError.RESOURCE_NOT_FOUND
                    .apply(uri);
        }

        String markdown;

        try {
            markdown = noticeFacade
                    .notices(
                            matcher
                                    .group(1),
                            matcher
                                    .group(2)
                    )
                    .orElseThrow(() -> McpError.RESOURCE_NOT_FOUND
                            .apply(uri));
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "cannot read pack notices",
                    exception
            );
        }

        return ReadResourceResult
                .builder(List
                        .of(TextResourceContents
                                .builder(
                                        uri,
                                        markdown
                                )
                                .mimeType(MIME_TYPE)
                                .build()))
                .build();
    }
}
