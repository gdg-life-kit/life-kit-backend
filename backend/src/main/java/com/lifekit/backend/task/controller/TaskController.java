package com.lifekit.backend.task.controller;

import com.lifekit.backend.task.dto.TaskListResponse;
import com.lifekit.backend.task.dto.TaskPermissionRequest;
import com.lifekit.backend.task.dto.TaskPermissionResponse;
import com.lifekit.backend.task.dto.TaskRequest;
import com.lifekit.backend.task.dto.TaskResponse;
import com.lifekit.backend.task.service.TaskService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me/tasks")
public class TaskController {

    private final TaskService taskService;

    public TaskController(TaskService taskService) {
        this.taskService = taskService;
    }

    @GetMapping
    public ResponseEntity<TaskListResponse> getTasks(
            @AuthenticationPrincipal Jwt jwt) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(taskService.getTasks(jwt.getSubject()));
    }

    @PostMapping
    public ResponseEntity<TaskResponse> create(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody TaskRequest request) {

        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(taskService.create(jwt.getSubject(), request));
    }

    @PutMapping("/{taskId}")
    public ResponseEntity<TaskResponse> update(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String taskId,
            @Valid @RequestBody TaskRequest request) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(taskService.update(jwt.getSubject(), taskId, request));
    }

    @PutMapping("/{taskId}/delegate-permission")
    public ResponseEntity<TaskPermissionResponse> setPermission(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String taskId,
            @Valid @RequestBody TaskPermissionRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(taskService.setPermission(jwt.getSubject(), taskId, request));
    }

    @DeleteMapping("/{taskId}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String taskId) {

        taskService.delete(jwt.getSubject(), taskId);

        return ResponseEntity.noContent()
                .cacheControl(CacheControl.noStore())
                .build();
    }
}
