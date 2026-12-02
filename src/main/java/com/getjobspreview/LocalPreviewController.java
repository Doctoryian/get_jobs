package com.getjobspreview;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.resume.ResumeImportData;
import com.getjobs.application.resume.ResumeRevisionAdvice;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api/local-preview")
final class LocalPreviewController {
    private static final int MAX_PLAN_BYTES = 24 * 1024;
    private static final int MAX_ADVICE_BYTES = 48 * 1024;
    private static final int MAX_DECISION_BYTES = 4096;
    private final LocalPreviewRuns runs;
    private final ResumeRevisionAdvice advice;
    private final ObjectMapper json;

    LocalPreviewController(LocalPreviewRuns runs, ResumeRevisionAdvice advice, ObjectMapper json) {
        this.runs = runs;
        this.advice = advice;
        this.json = json;
    }

    @GetMapping("/workspace")
    LocalPreviewRuns.Overview workspace() {
        return runs.overview();
    }

    @PostMapping(path = "/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    LocalPreviewRuns.RunView prepare(HttpServletRequest request) throws IOException {
        return runs.prepare(readJson(request, LocalPreviewRuns.PlanInput.class, MAX_PLAN_BYTES,
                "试跑计划过大，请减少岗位数量。", "试跑计划格式有误。"));
    }

    @PostMapping(path = "/resume-advice/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResumeRevisionAdvice.Preview advice(HttpServletRequest request) throws IOException {
        return advice.preview(readJson(request, ResumeRevisionAdvice.Input.class, MAX_ADVICE_BYTES,
                "简历对照请求过大。", "简历对照请求格式有误。"));
    }

    @PostMapping(path = "/resume-advice/versions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    ResumeRevisionAdvice.Saved saveAdvice(HttpServletRequest request) throws IOException {
        return advice.save(readJson(request, ResumeRevisionAdvice.Selection.class, MAX_ADVICE_BYTES,
                "简历建议请求过大。", "简历建议格式有误。"));
    }

    private <T> T readJson(HttpServletRequest request, Class<T> type, int limit,
                           String tooLarge, String invalid) throws IOException {
        if (request.getContentLengthLong() > limit) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, tooLarge);
        byte[] body = request.getInputStream().readNBytes(limit + 1);
        if (body.length > limit) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, tooLarge);
        try {
            return json.readerFor(type)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(body);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid);
        }
    }

    @GetMapping("/runs/{id}")
    LocalPreviewRuns.RunView detail(@PathVariable("id") String id) {
        return runs.detail(id);
    }

    @PostMapping("/runs/{id}/start")
    LocalPreviewRuns.RunView start(@PathVariable("id") String id) {
        return runs.start(id);
    }

    @PostMapping("/runs/{id}/stop")
    LocalPreviewRuns.RunView stop(@PathVariable("id") String id) {
        return runs.cancel(id);
    }

    @PostMapping(path = "/search-cycle/accept", consumes = MediaType.APPLICATION_JSON_VALUE)
    LocalPreviewRuns.CycleChange acceptOffer(HttpServletRequest request) throws IOException {
        return runs.acceptOffer(readJson(request, LocalPreviewRuns.OfferInput.class, MAX_DECISION_BYTES,
                "Offer 确认请求过大。", "Offer 确认格式有误。"));
    }

    @PostMapping(path = "/search-cycle/resume", consumes = MediaType.APPLICATION_JSON_VALUE)
    LocalPreviewRuns.CycleChange resumeSearch(HttpServletRequest request) throws IOException {
        return runs.resumeSearch(readJson(request, LocalPreviewRuns.ResumeInput.class, MAX_DECISION_BYTES,
                "恢复请求过大。", "恢复请求格式有误。"));
    }

    @GetMapping("/report")
    LocalPreviewRuns.Report report(@RequestParam("day") String day) {
        return runs.report(day);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> showProblem(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }

    @ExceptionHandler(ResumeImportData.Problem.class)
    ResponseEntity<Map<String, String>> showAdviceProblem(ResumeImportData.Problem error) {
        return ResponseEntity.status(error.status()).body(Map.of("message", error.getMessage()));
    }
}
