package com.lifekit.backend.notification.dto;

public record NotificationSettings(boolean handoverEnabled, boolean expiryEnabled) {
    public static final NotificationSettings DEFAULT = new NotificationSettings(true, true);
}
