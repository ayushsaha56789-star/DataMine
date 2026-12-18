package com.datamine.migration.web;

import com.datamine.common.web.PageResponse;
import com.datamine.migration.dto.NotifyDtos.NotificationDto;
import com.datamine.migration.dto.NotifyDtos.NotificationSummary;
import com.datamine.migration.service.NotificationService;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** The signed-in user's messages (the bell). Everyone signed in has their own; nobody sees anyone else's. */
@RestController
@RequestMapping("/api/notifications")
@PreAuthorize("isAuthenticated()")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    public PageResponse<NotificationDto> list(
            @RequestParam(defaultValue = "false") boolean unread,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return notifications.list(unread, page, size);
    }

    /** How many are unread and the newest id: what the bell asks for every few seconds. */
    @GetMapping("/summary")
    public NotificationSummary summary() {
        return notifications.summary();
    }

    @PostMapping("/{id}/read")
    public NotificationDto read(@PathVariable Long id) {
        return notifications.read(id);
    }

    @PostMapping("/read-all")
    public Map<String, Integer> readAll() {
        return Map.of("read", notifications.readAll());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        notifications.delete(id);
    }
}
