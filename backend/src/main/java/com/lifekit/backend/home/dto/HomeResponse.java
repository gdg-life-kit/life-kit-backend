package com.lifekit.backend.home.dto;

import java.util.List;

public record HomeResponse(
        boolean lifeInfoReady,
        boolean delegateConnected,
        boolean emergencyReady,
        List<String> activeHandoverIds,
        long unreadCount) {}
