package com.getjobs.application.resume;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.getjobs.application.resume.ResumeImportData.*;

@Slf4j
@RestController
@RequestMapping("/api/resume-imports")
@RequiredArgsConstructor
public class ResumeImportController {
    private final ResumeImportStore store;
    private final LocalResumeReader reader;

    @GetMapping
    public List<Source> list() {
        return store.list();
    }

    @GetMapping("/versions/recent")
    public List<ResumeImportStore.VersionReference> recentVersions() {
        return store.recentConfirmedVersions();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Detail upload(@RequestPart("file") MultipartFile file) throws IOException {
        validateSize(file);
        String name = cleanName(file.getOriginalFilename());
        String mime = mediaType(name);
        byte[] bytes = checkedBytes(file, mime);
        Recognition recognition = reader.read(bytes, mime);
        return store.store(name, mime, bytes, recognition);
    }

    @PostMapping(path = "/{sourceId}/versions/{versionId}/verify-export", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResumeExportCheck verifyExport(@PathVariable("sourceId") String sourceId, @PathVariable("versionId") String versionId,
                                          @RequestPart("file") MultipartFile file,
                                          @RequestParam(value = "include", required = false) List<String> included) throws IOException {
        validateSize(file);
        String mime = mediaType(cleanName(file.getOriginalFilename()));
        if (!MediaType.APPLICATION_PDF_VALUE.equals(mime)) {
            throw problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "请选用从投递附件预览另存的 PDF。");
        }
        var version = store.confirmedSnapshot(checkedId(sourceId), checkedId(versionId))
                .orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "找不到指定的本机核对版。"));
        return ResumeExportCheck.compare(version.fields(), included == null ? List.of() : included,
                reader.read(checkedBytes(file, mime), mime));
    }

    private static void validateSize(MultipartFile file) {
        if (file.isEmpty()) throw problem(HttpStatus.BAD_REQUEST, "请选择非空的简历文件。");
        if (file.getSize() > LocalResumeReader.MAX_BYTES) {
            throw problem(HttpStatus.PAYLOAD_TOO_LARGE, "简历文件不能超过 8 MB。");
        }
    }

    private static byte[] checkedBytes(MultipartFile file, String mime) throws IOException {
        byte[] bytes = file.getBytes();
        if ("application/pdf".equals(mime) && !isPdf(bytes)) {
            throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "文件没有有效的 PDF 文件头。");
        }
        return bytes;
    }

    @GetMapping("/{id}")
    public Detail detail(@PathVariable String id) {
        return store.find(id);
    }

    @PutMapping("/{id}/draft")
    public Map<String, String> draft(@PathVariable String id, @RequestBody ReviewInput review) {
        Map<String, String> fields = reviewFields(review.fields());
        store.saveDraft(id, fields);
        return fields;
    }

    @PostMapping("/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public Version confirm(@PathVariable String id, @RequestBody ConfirmInput input) {
        if (!input.confirmed()) throw problem(HttpStatus.BAD_REQUEST, "请先人工核对并确认简历字段。");
        String label = versionLabel(input.label());
        Map<String, String> fields = reviewFields(input.fields());
        if (fields.isEmpty()) throw problem(HttpStatus.BAD_REQUEST, "请至少填写一个已核对的简历字段。");
        return store.appendVersion(id, label, fields);
    }

    @GetMapping("/{sourceId}/versions/{versionId}/reference")
    public ResumeImportStore.VersionReference versionReference(@PathVariable("sourceId") String sourceId,
                                                                @PathVariable("versionId") String versionId) {
        return store.confirmedVersion(checkedId(sourceId), checkedId(versionId))
                .orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "找不到指定的本机核对版。"));
    }

    @GetMapping("/{id}/original")
    public ResponseEntity<byte[]> original(@PathVariable String id) {
        Original original = store.original(id);
        String suffix = switch (original.mediaType()) {
            case "application/pdf" -> ".pdf";
            case "image/png" -> ".png";
            default -> ".jpg";
        };
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(original.bytes().length).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("get-jobs-resume" + suffix).build().toString())
                .body(original.bytes());
    }

    @ExceptionHandler(Problem.class)
    ResponseEntity<Map<String, String>> onProblem(Problem problem) {
        return ResponseEntity.status(problem.status()).body(Map.of("message", problem.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String, String>> limit() {
        return ResponseEntity.status(413).body(Map.of("message", "简历文件不能超过 8 MB。"));
    }

    @ExceptionHandler({MissingServletRequestPartException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, String>> invalidInput() {
        return ResponseEntity.badRequest().body(Map.of("message", "没有收到简历文件或请求内容不完整。"));
    }

    @ExceptionHandler({IOException.class, org.springframework.dao.DataAccessException.class, IllegalStateException.class})
    ResponseEntity<Map<String, String>> storageError(Exception error) {
        log.warn("本机简历读取或存储未完成 ({})", error.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(Map.of("message", "本机简历读取或存储未完成，请检查服务和磁盘。"));
    }

    private static String cleanName(String original) {
        if (original == null) throw problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "只支持 PDF、PNG 或 JPG 简历。");
        String normalized = original.replace('\\', '/');
        String name = cleanText(normalized.substring(normalized.lastIndexOf('/') + 1)).replaceAll("\\s+", " ");
        if (name.isEmpty() || name.length() > 128) throw problem(HttpStatus.BAD_REQUEST, "文件名称为空或过长。");
        return name;
    }

    private static String mediaType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        throw problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "只支持 PDF、PNG 或 JPG 简历。");
    }

    private static boolean isPdf(byte[] bytes) {
        return bytes.length > 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
    }

    public record ReviewInput(Map<String, String> fields) {}
    public record ConfirmInput(String label, boolean confirmed, Map<String, String> fields) {}
}
