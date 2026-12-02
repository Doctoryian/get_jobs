package com.getjobs.application.resume;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.getjobs.application.resume.ResumeImportData.*;

@Component
@Slf4j
class LocalResumeReader {
    static final int MAX_BYTES = 8 * 1024 * 1024;
    static final int MAX_PAGES = 8;
    private static final int MAX_PAGE_TEXT = 6000;
    private static final long MAX_PIXELS = 20_000_000;
    private static final int MAX_EDGE = 6000;
    private static final int MAX_TOOL_OUTPUT = 512 * 1024;
    private static final Duration DEADLINE = Duration.ofSeconds(35);
    private static final String PDF = "application/pdf";
    private final ObjectMapper json;
    private final String python;
    private final String ocrLanguage;
    private final Semaphore slot = new Semaphore(1);

    LocalResumeReader(ObjectMapper json, Environment environment) {
        this.json = json;
        python = environment.getProperty("getjobs.resume.python", environment.getProperty("GETJOBS_RESUME_PYTHON", "python"));
        ocrLanguage = environment.getProperty("getjobs.resume.ocr-language",
                environment.getProperty("GETJOBS_RESUME_OCR_LANGUAGE", "zh-Hans"));
    }

    Recognition read(byte[] bytes, String mediaType) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw problem(HttpStatus.PAYLOAD_TOO_LARGE, "请选择不超过 8 MB 的非空简历文件。");
        }
        if (!slot.tryAcquire()) {
            throw problem(HttpStatus.SERVICE_UNAVAILABLE, "正在识别另一份简历，请稍后再试。");
        }
        Path temp = null;
        try {
            var warnings = new ArrayList<String>();
            if (!PDF.equals(mediaType)) {
                validateImage(bytes, "image/png".equals(mediaType) ? "png" : "jpeg");
            }
            long deadline = System.nanoTime() + DEADLINE.toNanos();
            temp = Files.createTempDirectory("getjobs-resume-");
            String suffix = PDF.equals(mediaType) ? ".pdf" : "image/png".equals(mediaType) ? ".png" : ".jpg";
            Path input = Files.write(temp.resolve("source" + suffix), bytes);
            List<Page> pages = PDF.equals(mediaType)
                    ? readPdf(temp, input, warnings, deadline)
                    : List.of(ocr(temp, input, 1, "", warnings, deadline));
            return ResumeFieldRecognition.suggest(pages, warnings);
        } catch (IOException e) {
            log.warn("暂未完成简历解析 ({})", e.getClass().getSimpleName());
            throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "本机无法读取这份简历。请检查文件后重试。");
        } finally {
            try {
                clean(temp);
            } finally {
                slot.release();
            }
        }
    }

    private List<Page> readPdf(Path dir, Path input, List<String> warnings, long deadline) throws IOException {
        if (python.isBlank()) throw missingPdf();
        Path script = copyHelper(dir, "read-pdf.py");
        Tool pdf = run(List.of(python, "-I", "-B", "-X", "utf8", script.toString(), input.toString(),
                Integer.toString(MAX_PAGES), Integer.toString(MAX_PAGE_TEXT)), dir, deadline);
        if (pdf.code() != 0) {
            throw switch (pdf.code()) {
                case -1, 10 -> missingPdf();
                case -2 -> problem(HttpStatus.GATEWAY_TIMEOUT, "PDF 解析超时，请尝试拆成较短的文件。");
                case 11 -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "不接受受密码保护的 PDF。请先另存为未加密副本。");
                case 12 -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "PDF 必须有 1–8 页。");
                default -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "文件不是可以读取的 PDF，或内容已损坏。");
            };
        }
        List<PdfPage> decoded = json.readValue(pdf.text(), new TypeReference<>() {});
        if (decoded.isEmpty() || decoded.size() > MAX_PAGES) {
            throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "PDF 读不到有效页面。");
        }
        List<Page> pages = new ArrayList<>();
        for (PdfPage page : decoded) {
            if (page.clipped()) warnings.add("TEXT_TRUNCATED");
            String text = pageText(page.text(), warnings);
            pages.add(page.rendered()
                    ? ocr(dir, dir.resolve("page-" + page.number() + ".png"), page.number(), text, warnings, deadline)
                    : new Page(page.number(), "pdf-text", text));
        }
        return pages;
    }

    private static Problem missingPdf() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE,
                "尚未配置本地 PDF 解析器。请设置 GETJOBS_RESUME_PYTHON，指向已安装 pypdfium2 和 Pillow 的 Python。");
    }

    private Page ocr(Path dir, Path input, int number, String fallback, List<String> warnings, long deadline)
            throws IOException {
        String windowsRoot = System.getenv("SystemRoot");
        if (windowsRoot == null || !System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows") || ocrLanguage.isBlank()) {
            warnings.add("OCR_UNAVAILABLE");
            return new Page(number, "manual", fallback);
        }
        Path shell = Path.of(windowsRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        Path script = dir.resolve("read-image.ps1");
        if (!Files.isRegularFile(script)) copyHelper(dir, "read-image.ps1");
        Tool result = run(List.of(shell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive", "-File",
                script.toString(), input.toString(), ocrLanguage, Integer.toString(MAX_PAGE_TEXT)), dir, deadline);
        if (result.code() != 0) {
            warnings.add(result.code() == -2 ? "OCR_TIME_LIMIT" : "OCR_UNAVAILABLE");
            return new Page(number, "manual", fallback);
        }
        String recognized = pageText(result.text(), warnings);
        if (recognized.isBlank()) {
            warnings.add("OCR_EMPTY");
            return new Page(number, "manual", fallback);
        }
        return new Page(number, "ocr", recognized);
    }

    private static String pageText(String raw, List<String> warnings) {
        String text = cleanText(raw);
        if (text.length() > MAX_PAGE_TEXT) {
            warnings.add("TEXT_TRUNCATED");
            return text.substring(0, Character.isHighSurrogate(text.charAt(MAX_PAGE_TEXT - 1)) ? MAX_PAGE_TEXT - 1 : MAX_PAGE_TEXT);
        }
        return text;
    }

    private static void validateImage(byte[] bytes, String format) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "图片格式不正确或已损坏。");
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                if (!format.equalsIgnoreCase(reader.getFormatName())) {
                    throw problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "图片内容与扩展名不一致。");
                }
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > MAX_EDGE || height > MAX_EDGE || (long) width * height > MAX_PIXELS) {
                    throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "图片过大：最长边 6,000 像素，总面积 2,000 万像素。");
                }
                if (reader.read(0) == null) throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "无法解码这张图片。");
            } finally {
                reader.dispose();
            }
        }
    }

    private static Path copyHelper(Path dir, String name) throws IOException {
        Path target = dir.resolve(name);
        try (var resource = new ClassPathResource("getjobs-tools/resume-import/" + name).getInputStream()) {
            Files.copy(resource, target);
        }
        return target;
    }

    private static Tool run(List<String> args, Path dir, long deadline) {
        if (deadline - System.nanoTime() <= 0) return new Tool(-2, "");
        Process process;
        try {
            process = new ProcessBuilder(args).directory(dir.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            return new Tool(-1, "");
        }
        var reader = new FutureTask<>(() -> {
            try (var input = process.getInputStream()) {
                return input.readNBytes(MAX_TOOL_OUTPUT + 1);
            }
        });
        Thread.startVirtualThread(reader);
        try {
            var output = reader.get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (output.length > MAX_TOOL_OUTPUT) return new Tool(-3, "");
            if (!process.waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) return new Tool(-2, "");
            return new Tool(process.exitValue(), new String(output, StandardCharsets.UTF_8));
        } catch (TimeoutException e) {
            return new Tool(-2, "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw problem(HttpStatus.SERVICE_UNAVAILABLE, "本机识别已中止。");
        } catch (ExecutionException e) {
            return new Tool(-3, "");
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                try {
                    process.waitFor(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            reader.cancel(true);
        }
    }

    private static long remaining(long deadline) {
        return Math.max(1, deadline - System.nanoTime());
    }

    private static void clean(Path temp) {
        if (temp == null) return;
        boolean allDeleted = true;
        try (var paths = Files.newDirectoryStream(temp)) {
            for (Path file : paths) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                    allDeleted = false;
                    log.warn("未能清理单个本机简历解析临时文件 ({})", e.getClass().getSimpleName());
                }
            }
        } catch (IOException e) {
            log.warn("未能遍历本机简历解析临时目录 ({})", e.getClass().getSimpleName());
            return;
        }
        if (!allDeleted) return;
        try {
            Files.deleteIfExists(temp);
        } catch (IOException e) {
            log.warn("未能移除简历解析临时目录 ({})", e.getClass().getSimpleName());
        }
    }

    private record Tool(int code, String text) {}
    private record PdfPage(int number, String text, boolean rendered, boolean clipped) {}
}
