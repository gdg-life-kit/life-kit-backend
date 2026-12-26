package com.lifekit.backend.ratelimit;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = "lifekit.rate-limit.limits.hand-02=1")
class RateLimitTransactionTest {

    @Test
    void businessRollbackDoesNotRefundRequest(@Autowired RateLimitService service,
                                               @Autowired PlatformTransactionManager manager) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            service.checkHandoverStart(1);
            status.setRollbackOnly();
        });
        assertThrows(RateLimitExceededException.class, () -> service.checkHandoverStart(1));
    }
}
