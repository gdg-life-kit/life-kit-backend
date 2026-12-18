package com.lifekit.backend.task.dto;

import java.util.List;

public record TaskListResponse(
        List<TaskResponse> items) {}
