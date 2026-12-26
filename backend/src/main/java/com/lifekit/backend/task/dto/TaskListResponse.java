package com.lifekit.backend.task.dto;

import java.util.List;

public record TaskListResponse(
        List<TaskResponse> items,
        ActiveDelegation activeDelegation) {

    // 미허용 건수는 안내용이다. 연결만으로 기존 업무에 권한을 부여하지 않는다.
    public record ActiveDelegation(
            String delegationId, String delegateName, long settingsVersion, long unallowedTaskCount) {}
}
