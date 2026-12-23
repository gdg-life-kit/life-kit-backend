package com.lifekit.backend.tasklink.service;

import static com.lifekit.backend.tasklink.service.TaskLinkException.Code.INVALID_LINK;

import java.util.Enumeration;
import java.util.regex.Pattern;

public final class TaskLinkCredential {

    private static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final String SCHEME = "Bearer ";
    private final String token;

    private TaskLinkCredential(String token) {
        this.token = token;
    }

    // 헤더 형식 확인만으로는 인증되지 않는다. 실제 접근은 authorizeRequest에서 검증한다.
    public static TaskLinkCredential fromHeaders(Enumeration<String> headers) {
        if (headers == null || !headers.hasMoreElements()) {
            throw new TaskLinkException(INVALID_LINK);
        }
        String header = headers.nextElement();
        if (headers.hasMoreElements() || header == null || !header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
            throw new TaskLinkException(INVALID_LINK);
        }
        // Bearer 뒤의 ASCII 공백만 허용한다. 쉼표로 합쳐진 중복 헤더와 JWT는 토큰 형식에서 차단된다.
        int start = SCHEME.length();
        while (start < header.length() && header.charAt(start) == ' ') {
            start++;
        }
        String value = header.substring(start);
        if (!validFormat(value)) {
            throw new TaskLinkException(INVALID_LINK);
        }
        return new TaskLinkCredential(value);
    }

    static boolean validFormat(String value) {
        return value != null && TOKEN_FORMAT.matcher(value).matches();
    }

    String value() {
        return token;
    }

    @Override
    public String toString() {
        return "[REDACTED]";
    }
}
