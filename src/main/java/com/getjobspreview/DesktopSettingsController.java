package com.getjobspreview;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

@RestController
@RequestMapping("/api/desktop")
final class DesktopSettingsController {
    private final DesktopUpdateService desktop;

    DesktopSettingsController(DesktopUpdateService desktop) {
        this.desktop = desktop;
    }

    @GetMapping("/settings")
    DesktopUpdateService.Snapshot settings() {
        return desktop.snapshot();
    }

    @PutMapping("/settings")
    DesktopUpdateService.Snapshot settings(@RequestBody JsonNode body) {
        if (!body.isObject() || body.isEmpty()) throw badRequest();
        var auto = body.get("autoCheck");
        var close = body.get("closeAction");
        if (body.size() != (auto != null ? 1 : 0) + (close != null ? 1 : 0)
                || (auto != null && !auto.isBoolean()) || (close != null && !close.isTextual())) {
            throw badRequest();
        }
        DesktopPreferences.CloseAction action;
        try {
            action = close == null ? null : DesktopPreferences.CloseAction.valueOf(close.textValue());
        } catch (IllegalArgumentException invalid) {
            throw badRequest();
        }
        try {
            return desktop.changeSettings(auto == null ? null : auto.booleanValue(), action);
        } catch (IOException problem) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Desktop settings could not be saved");
        }
    }

    @PostMapping("/update/check")
    DesktopUpdateService.Snapshot check() {
        return desktop.manualCheck();
    }

    @PostMapping("/update/dismiss")
    DesktopUpdateService.Snapshot dismiss(@RequestBody JsonNode body) {
        var version = body.path("version");
        if (!body.isObject() || body.size() != 1 || !version.isTextual()
                || !DesktopReleaseCheck.supportsVersion(version.textValue())) throw badRequest();
        return desktop.dismissNotice(version.textValue());
    }

    private static ResponseStatusException badRequest() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid desktop settings");
    }
}
