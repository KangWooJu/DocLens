package io.github.kangwooju.doclens.pipeline.pack.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalCopy;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * classpath legal/ 아래 상류 LICENSE와 NOTICE 틀 고정본
 * 출처 버전마다 <project>-<exactVersion>/ 디렉터리에 LICENSE.txt, NOTICE.txt, source.json
 * 문서 끝에 복제 조건 문단이 있는 출처는 그 문단 글 COPY-TERMS.txt도 둠
 */
@Component
public class LegalCopyStore {

    /** 고정본 classpath 디렉터리 */
    public static final String ROOT = "legal/";

    /** 문서 복제 조건 문단 고정본 파일 이름, source.json documentCopyTerms가 있을 때만 */
    public static final String COPY_TERMS = "COPY-TERMS.txt";

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    // legal/ 아래 상대 경로와 bytes, 경로 code point 순
    private final Map<String, byte[]> files;

    /** classpath legal/ 아래 모든 파일 */
    public LegalCopyStore() {

        this(classpathFiles());
    }

    /** legal/ 아래 상대 경로와 bytes */
    public LegalCopyStore(Map<String, byte[]> files) {

        Map<String, byte[]> sorted = new TreeMap<>(CanonicalJson::compareCodePoints);

        for (Map.Entry<String, byte[]> entry : files
                .entrySet()) {
            sorted
                    .put(
                            entry
                                    .getKey(),
                            entry
                                    .getValue()
                                    .clone()
                    );
        }

        this.files = sorted;
    }

    /** 모든 고정본 파일의 상대 경로와 bytes 사본, 경로 code point 순 */
    public Map<String, byte[]> files() {

        Map<String, byte[]> copy = new TreeMap<>(CanonicalJson::compareCodePoints);

        for (Map.Entry<String, byte[]> entry : files
                .entrySet()) {
            copy
                    .put(
                            entry
                                    .getKey(),
                            entry
                                    .getValue()
                                    .clone()
                    );
        }

        return copy;
    }

    /** 모든 파일의 {path, sha256} 목록(path code point 순) canonical JSON의 sha256, 처리 설정 preimage 값 */
    public String digest() {

        return digest("");
    }

    /**
     * project와 정확 버전 디렉터리 파일만의 요약값, 형식은 digest()와 같음
     * Pack 메타 legalDigest 값, 다른 버전 고정본을 더해도 바뀌지 않음
     */
    public String digest(
            String project,
            String exactVersion
    ) {

        return digest(project + "-" + exactVersion + "/");
    }

    // 상대 경로가 접두어로 시작하는 파일의 {path, sha256} 목록 canonical JSON의 sha256
    private String digest(String prefix) {

        List<Object> entries = new ArrayList<>();

        for (Map.Entry<String, byte[]> entry : files
                .entrySet()) {
            if (!entry
                    .getKey()
                    .startsWith(prefix)) {
                continue;
            }

            entries
                    .add(Map
                            .of(
                                    "path",
                                    entry
                                            .getKey(),
                                    "sha256",
                                    sha256(entry
                                            .getValue())
                            ));
        }

        return CanonicalJson
                .sha256(CanonicalJson
                        .write(entries));
    }

    /** project와 정확 버전의 고정본, 디렉터리나 파일이 없거나 source.json을 읽지 못하면 빈 값 */
    public Optional<LegalCopy> copy(
            String project,
            String exactVersion
    ) {

        String directory = project + "-" + exactVersion + "/";
        byte[] source = files
                .get(directory + "source.json");
        byte[] license = files
                .get(directory + "LICENSE.txt");
        byte[] notice = files
                .get(directory + "NOTICE.txt");

        if (source == null || license == null || notice == null) {
            return Optional
                    .empty();
        }

        JsonNode json;

        try {
            json = JSON
                    .readTree(source);
        } catch (JacksonException exception) {
            return Optional
                    .empty();
        }

        if (!project
                .equals(text(
                        json,
                        "project"
                )) || !exactVersion
                        .equals(text(
                                json,
                                "exactVersion"
                        ))) {
            return Optional
                    .empty();
        }

        // 복제 조건 문단 파일, source.json이 선언할 때만 읽음
        byte[] terms = json
                .has("documentCopyTerms") ? files
                        .get(directory + COPY_TERMS) : null;

        // source.json이 복제 조건 문단을 선언했는데 그 파일이 없는 경우
        if (json
                .has("documentCopyTerms") && terms == null) {
            return Optional
                    .empty();
        }

        return Optional
                .of(new LegalCopy(
                        project,
                        exactVersion,
                        text(
                                json,
                                "repository"
                        ),
                        text(
                                json,
                                "tag"
                        ),
                        text(
                                json,
                                "commit"
                        ),
                        text(
                                json,
                                "license"
                        ),
                        text(
                                json
                                        .path("licenseFile"),
                                "path"
                        ),
                        text(
                                json
                                        .path("licenseFile"),
                                "sha256"
                        ),
                        sha256(license),
                        new String(
                                license,
                                StandardCharsets.UTF_8
                        ),
                        text(
                                json
                                        .path("noticeTemplate"),
                                "path"
                        ),
                        text(
                                json
                                        .path("noticeTemplate"),
                                "sha256"
                        ),
                        sha256(notice),
                        new String(
                                notice,
                                StandardCharsets.UTF_8
                        ),
                        text(
                                json,
                                "copyrightYear"
                        ),
                        text(
                                json
                                        .path("documentCopyTerms"),
                                "path"
                        ),
                        text(
                                json
                                        .path("documentCopyTerms"),
                                "sha256"
                        ),
                        terms == null ? "" : new String(
                                terms,
                                StandardCharsets.UTF_8
                        )
                ));
    }

    // 문자열 필드, 없으면 빈 문자열
    private static String text(
            JsonNode node,
            String field
    ) {

        return node
                .path(field)
                .asString("");
    }

    // classpath legal/ 아래 파일, 디렉터리 항목 제외, 상대 경로는 디렉터리 URL 뒤 부분
    private static Map<String, byte[]> classpathFiles() {

        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(LegalCopyStore.class
                .getClassLoader());
        Map<String, byte[]> found = new TreeMap<>();

        try {
            String root = decoded(resolver
                    .getResource("classpath:" + ROOT)
                    .getURL()
                    .toString());

            for (Resource resource : resolver
                    .getResources("classpath:" + ROOT + "**")) {
                String url = decoded(resource
                        .getURL()
                        .toString());

                if (url
                        .endsWith("/") || !resource
                                .isReadable()) {
                    continue;
                }

                if (!url
                        .startsWith(root)) {
                    throw new IllegalStateException("legal copy " + url + " is not under " + root);
                }

                found
                        .put(
                                url
                                        .substring(root
                                                .length()),
                                resource
                                        .getContentAsByteArray()
                        );
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }

        return found;
    }

    // URL 퍼센트 인코딩을 푼 문자열
    private static String decoded(String url) {

        return URLDecoder
                .decode(
                        url,
                        StandardCharsets.UTF_8
                );
    }

    // bytes의 접두어 없는 SHA-256 hex
    private static String sha256(byte[] bytes) {

        try {
            return HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
