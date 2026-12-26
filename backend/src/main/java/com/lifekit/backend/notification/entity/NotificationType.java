package com.lifekit.backend.notification.entity;

public enum NotificationType {
    DELEGATION_INVITED,
    DELEGATION_ACCEPTED,
    DELEGATION_REJECTED,
    TASK_REJECTED,
    EXPIRING_SOON,
    DELIVERY_FAILED;

    public boolean requiresDelegation() {
        return switch (this) {
            case DELEGATION_INVITED, DELEGATION_ACCEPTED, DELEGATION_REJECTED -> true;
            case TASK_REJECTED, EXPIRING_SOON, DELIVERY_FAILED -> false;
        };
    }
}
