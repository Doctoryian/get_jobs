package com.getjobs.application.history;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Reads the selected local SQLite database through LocalJobHistoryRepository without loading any worker. */
@RestController
@RequestMapping("/api/workspace/history")
public class LocalJobHistoryController {
    private static final Logger LOG = LoggerFactory.getLogger(LocalJobHistoryController.class);
    private static final int MAX_PAGE_SIZE = 60;
    private static final int MAX_PAGE = 100_000;

    private final LocalJobHistoryRepository repository;

    public LocalJobHistoryController(LocalJobHistoryRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/{source}")
    LocalJobHistoryRepository.HistoryPage list(@PathVariable("source") String key,
                                               @RequestParam(name = "page", defaultValue = "1") int page,
                                               @RequestParam(name = "size", defaultValue = "60") int size) {
        if (!repository.supportsSource(key)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未知的岗位来源。");
        }
        if (page < 1 || page > MAX_PAGE || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "岗位历史分页超出范围。");
        }
        return repository.listPage(key, page, size);
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Map<String, String>> unreadable(DataAccessException problem) {
        LOG.warn("Cannot read local job history ({})", problem.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("message", "当前来源的本机记录不可读。可换一个来源或返回手工录入。"));
    }
}
