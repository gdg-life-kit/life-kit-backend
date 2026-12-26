package com.lifekit.backend.accesslog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import com.lifekit.backend.handover.end.repository.HandoverEndRepository;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.stubbing.Answer;
import org.springframework.test.util.AopTestUtils;

class AccessConcurrencyIntegrationTest extends AccessConcurrencyFixture {

    @ParameterizedTest
    @CsvSource({"1,false", "2,true"})
    void closureFirstDeniesWaitingRead(long id, boolean expire) throws Exception {
        String token = acceptedTask(id, false);
        read(token, true);
        long before = deadlocks();
        // 두 처리기가 인계 배타 잠금을 얻은 직후, 업무를 변경하기 직전에만 멈춘다.
        var locked = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        Answer<Object> pause = call -> {
            locked.countDown();
            assertThat(proceed.await(20, TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        };
        if (expire) {
            doAnswer(pause).when(expiring).expireIfDue(eq(id), any());
        } else {
            // MANDATORY 트랜잭션 프록시는 실제 종료 요청에서만 실행한다.
            HandoverEndRepository target = AopTestUtils.getUltimateTargetObject(ending);
            doAnswer(pause).when(target).lockTasks(id);
        }
        try (var pool = Executors.newFixedThreadPool(2)) {
            var closing = pool.submit(() -> close(id, expire));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var reading = pool.submit(() -> { read(token, false); return null; });
            try {
                awaitLock("handovers");
            } finally {
                proceed.countDown();
            }
            try {
                closing.get(15, TimeUnit.SECONDS);
                reading.get(15, TimeUnit.SECONDS);
            } finally {
                assertThat(deadlocks()).as("InnoDB deadlocks").isEqualTo(before);
            }
        }
        assertHistory(id);
    }

    @ParameterizedTest
    @CsvSource({"3,false", "4,true"})
    void readFirstCommitsBeforeClosureAndNextReadIsDenied(long id, boolean expire) throws Exception {
        String token = acceptedTask(id, false);
        readBeforeChange(id, token, () -> close(id, expire), expire ? "handover_tasks" : "handovers");
        assertHistory(id);
    }
}
