package com.lifekit.backend.handover.allowed.service;

import static com.lifekit.backend.handover.allowed.service.AllowedTaskException.Code.*;

import com.lifekit.backend.handover.allowed.dto.AllowedTasksResponse;
import com.lifekit.backend.handover.allowed.repository.AllowedTaskRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AllowedTaskService {

    private final AllowedTaskRepository repository;
    private final ObjectProvider<Clock> clocks;

    // 설정 버전과 업무 목록을 같은 스냅샷에서 읽는다. HAND-02에서는 실행 시점에 다시 검증한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AllowedTasksResponse list(long authenticatedMemberId, String delegationId) {
        if (authenticatedMemberId <= 0) {
            throw new AllowedTaskException(AUTH_REQUIRED);
        }
        if (!AllowedTasksResponse.validId(delegationId)) {
            throw new AllowedTaskException(INVALID_INPUT);
        }
        try {
            var connection = repository.findConnection(delegationId, authenticatedMemberId)
                    .orElseThrow(() -> new AllowedTaskException(NOT_FOUND));
            if (!connection.allowed()) {
                throw new AllowedTaskException(FORBIDDEN);
            }
            var now = LocalDateTime.ofInstant(clocks.getIfAvailable(Clock::systemUTC).instant(), ZoneOffset.UTC)
                    .truncatedTo(ChronoUnit.MICROS);
            var items = repository.findEligible(connection.id(), authenticatedMemberId, now);
            return new AllowedTasksResponse(connection.ownerName(), delegationId, connection.settingsVersion(), items);
        } catch (DataAccessException | IllegalArgumentException e) {
            // 잘못된 필수 데이터는 임의로 잘라내지 않고 SQL과 개인정보를 제외한 오류로 처리한다.
            throw new AllowedTaskException(INTERNAL_ERROR);
        }
    }
}
