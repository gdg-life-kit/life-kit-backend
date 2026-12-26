package com.lifekit.backend.tasklink.service;

import static com.lifekit.backend.tasklink.service.TaskLinkException.Code.*;

public enum TaskLinkAction {
    PREVIEW, ACCEPT, REJECT, READ_WORK, WRITE_RECORD;

    // 반환값은 기존 결정을 그대로 반환해야 하는지 나타낸다. 이때 업무 변경과 거절 알림을 반복하지 않는다.
    boolean check(String status) {
        if (status == null) {
            throw new TaskLinkException(REQUEST_FORBIDDEN);
        }
        return switch (status) {
            case "EXPIRED", "REVOKED" -> throw new TaskLinkException(ACCESS_ENDED);
            case "PENDING" -> {
                if (this == READ_WORK || this == WRITE_RECORD) {
                    throw new TaskLinkException(REQUEST_FORBIDDEN);
                }
                yield false;
            }
            case "REJECTED" -> switch (this) {
                case PREVIEW -> false;
                case REJECT -> true;
                case ACCEPT -> throw new TaskLinkException(REQUEST_DECIDED);
                case READ_WORK, WRITE_RECORD -> throw new TaskLinkException(REQUEST_FORBIDDEN);
            };
            case "ACCEPTED", "IN_PROGRESS", "COMPLETED" -> switch (this) {
                case PREVIEW, READ_WORK -> false;
                case ACCEPT -> true;
                case REJECT -> throw new TaskLinkException(REQUEST_DECIDED);
                case WRITE_RECORD -> {
                    if ("COMPLETED".equals(status)) {
                        throw new TaskLinkException(WORK_COMPLETED);
                    }
                    yield false;
                }
            };
            default -> throw new TaskLinkException(REQUEST_FORBIDDEN);
        };
    }
}
