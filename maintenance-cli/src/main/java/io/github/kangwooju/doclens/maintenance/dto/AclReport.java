package io.github.kangwooju.doclens.maintenance.dto;

import java.util.List;

/**
 * check acl 결과, 검사한 칸 수와 기대와 다른 칸
 */
public record AclReport(
        String command,
        boolean match,
        int checked,
        List<Entry> mismatches
) {

    /** 역할 하나와 객체 하나의 권한 하나 */
    public record Entry(
            String role,
            String objectType,
            String object,
            String privilege,
            boolean expected,
            boolean actual
    ) {
    }
}
