package com.lifekit.backend.tasklink.service;

import static com.lifekit.backend.tasklink.service.TaskLinkAction.*;
import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TaskLinkActionTest {

    @ParameterizedTest
    @CsvSource({
            "PENDING,     OK, OK,              OK,              REQUEST_FORBIDDEN, REQUEST_FORBIDDEN",
            "ACCEPTED,    OK, REPEAT,          REQUEST_DECIDED, OK,                OK",
            "REJECTED,    OK, REQUEST_DECIDED, REPEAT,          REQUEST_FORBIDDEN, REQUEST_FORBIDDEN",
            "IN_PROGRESS, OK, REPEAT,          REQUEST_DECIDED, OK,                OK",
            "COMPLETED,   OK, REPEAT,          REQUEST_DECIDED, OK,                WORK_COMPLETED",
            "EXPIRED, ACCESS_ENDED, ACCESS_ENDED, ACCESS_ENDED, ACCESS_ENDED, ACCESS_ENDED",
            "REVOKED, ACCESS_ENDED, ACCESS_ENDED, ACCESS_ENDED, ACCESS_ENDED, ACCESS_ENDED",
            "UNKNOWN, REQUEST_FORBIDDEN, REQUEST_FORBIDDEN, REQUEST_FORBIDDEN, REQUEST_FORBIDDEN, REQUEST_FORBIDDEN"
    })
    void checksEveryAction(String status, String preview, String accept, String reject, String read, String write) {
        verifyAction(status, PREVIEW, preview);
        verifyAction(status, ACCEPT, accept);
        verifyAction(status, REJECT, reject);
        verifyAction(status, READ_WORK, read);
        verifyAction(status, WRITE_RECORD, write);
    }

    private void verifyAction(String status, TaskLinkAction action, String expected) {
        switch (expected) {
            case "OK" -> assertThat(action.check(status)).isFalse();
            case "REPEAT" -> assertThat(action.check(status)).isTrue();
            default -> assertThatThrownBy(() -> action.check(status))
                    .isInstanceOf(TaskLinkException.class).hasMessage(expected);
        }
    }
}
