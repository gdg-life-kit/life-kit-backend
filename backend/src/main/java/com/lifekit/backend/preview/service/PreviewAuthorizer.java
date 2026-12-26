package com.lifekit.backend.preview.service;

@FunctionalInterface
public interface PreviewAuthorizer {

    // #29 어댑터는 현재 요청의 TaskLinkCredential에 PREVIEW 권한을 검증한다.
    // 회원 인증이나 요청 파라미터를 사용하지 않고, 검증된 토큰의 내부 ID만 반환한다.
    long authorizePreview();
}
