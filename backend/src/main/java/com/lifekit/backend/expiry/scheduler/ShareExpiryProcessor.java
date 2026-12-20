package com.lifekit.backend.expiry.scheduler;

import com.lifekit.backend.expiry.service.ShareExpiryPolicy;

/**
 * 인계 업무의 만료 처리와 원본 업무의 공유 기한 예고를 구분한다.
 * 조회 시점과 처리 시점 사이에 기한이 바뀔 수 있어 저장 직전에도 대상 여부를 재검사한다.
 */
public interface ShareExpiryProcessor {

    // 마지막 업무가 만료돼도 인계 자체는 HAND-05 등 명시적 종료 절차에 맡긴다.
    void expireTasks(ShareExpiryPolicy policy);

    // 같은 업무·기한에 대한 알림 생성과 expiry_notified_at 기록은 한 트랜잭션에서 처리한다.
    void notifyOwners(ShareExpiryPolicy policy);
}
