package com.getjobs.application.resume;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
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
    private static final int MAX_IMAGE_WIDTH = 6000;
    private static final int MAX_IMAGE_HEIGHT = 24_000;
    private static final long MAX_IMAGE_PIXELS = 60_000_000L;
    private static final int OCR_TARGET_WIDTH = 2200;
    private static final int OCR_SINGLE_MAX_HEIGHT = 3600;
    private static final int OCR_SLICE_HEIGHT = 3000;
    private static final int OCR_SLICE_OVERLAP = 140;
    private static final int MAX_TOOL_OUTPUT = 512 * 1024;
    private static final Duration DEADLINE = Duration.ofSeconds(45);
    private static final String PDF = "application/pdf";
    private final ObjectMapper json;
    private final String python;
    private final boolean explicitPythonConfigured;
    private final boolean explicitPythonBlank;
    private final String ocrLanguage;
    private final Semaphore slot = new Semaphore(1);

    LocalResumeReader(ObjectMapper json, Environment environment) {
        this.json = json;
        boolean hasProp = environment.containsProperty("getjobs.resume.python");
        String propVal = environment.getProperty("getjobs.resume.python");
        String envVal = environment.getProperty("GETJOBS_RESUME_PYTHON");
        if (hasProp) {
            python = propVal == null ? "" : propVal.trim();
            explicitPythonBlank = python.isBlank();
            explicitPythonConfigured = !explicitPythonBlank;
        } else if (envVal != null && !envVal.isBlank()) {
            python = envVal.trim();
            explicitPythonBlank = false;
            explicitPythonConfigured = true;
        } else {
            python = "";
            explicitPythonBlank = false;
            explicitPythonConfigured = false;
        }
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
            BufferedImage decodedImage = null;
            if (!PDF.equals(mediaType)) {
                decodedImage = validateAndDecodeImage(bytes, "image/png".equals(mediaType) ? "png" : "jpeg");
            }
            long deadline = System.nanoTime() + DEADLINE.toNanos();
            temp = Files.createTempDirectory("getjobs-resume-");
            String suffix = PDF.equals(mediaType) ? ".pdf" : "image/png".equals(mediaType) ? ".png" : ".jpg";
            Path input = Files.write(temp.resolve("source" + suffix), bytes);
            List<Page> pages = PDF.equals(mediaType)
                    ? readPdf(temp, input, warnings, deadline)
                    : readImagePages(temp, input, decodedImage, warnings, deadline);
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
        if (explicitPythonBlank) {
            throw missingPdf();
        }
        if (explicitPythonConfigured) {
            Path script = copyHelper(dir, "read-pdf.py");
            Tool pdf = run(List.of(python, "-I", "-B", "-X", "utf8", script.toString(), input.toString(),
                    Integer.toString(MAX_PAGES), Integer.toString(MAX_PAGE_TEXT)), dir, deadline);
            if (pdf.code() == 0) {
                return decodePythonPdfPages(dir, pdf.text(), warnings, deadline);
            }
            if (pdf.code() != -1 && pdf.code() != 10) {
                throw switch (pdf.code()) {
                    case -2 -> problem(HttpStatus.GATEWAY_TIMEOUT, "PDF 解析超时，请尝试拆成较短的文件。");
                    case 11 -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "不接受受密码保护的 PDF。请先另存为未加密副本。");
                    case 12 -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "PDF 必须有 1–8 页。");
                    default -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "文件不是可以读取的 PDF，或内容已损坏。");
                };
            }
            log.info("配置的 Python PDF 解析器不可用（code={}），自动切换至内置纯 Java PDF 解析器", pdf.code());
        }
        return readPdfWithPdfBox(dir, input, warnings, deadline);
    }

    private List<Page> decodePythonPdfPages(Path dir, String rawJson, List<String> warnings, long deadline) throws IOException {
        List<PdfPage> decoded = json.readValue(rawJson, new TypeReference<>() {});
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

    /** 内置纯 Java PDF 提取器（Apache PDFBox），无需安装 Python 即可识别文字型和扫描型 PDF。 */
    private List<Page> readPdfWithPdfBox(Path dir, Path input, List<String> warnings, long deadline) throws IOException {
        try (PDDocument doc = Loader.loadPDF(input.toFile())) {
            if (doc.isEncrypted()) {
                throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "不接受受密码保护的 PDF。请先另存为未加密副本。");
            }
            int totalPages = doc.getNumberOfPages();
            if (totalPages < 1 || totalPages > MAX_PAGES) {
                throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "PDF 必须有 1–8 页。");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.setLineSeparator("\n");
            stripper.setWordSeparator(" ");
            PDFRenderer renderer = null;

            List<Page> pages = new ArrayList<>(totalPages);
            for (int pageNo = 1; pageNo <= totalPages; pageNo++) {
                if (deadline - System.nanoTime() <= 0) {
                    throw problem(HttpStatus.GATEWAY_TIMEOUT, "PDF 解析超时，请尝试拆成较短的文件。");
                }
                stripper.setStartPage(pageNo);
                stripper.setEndPage(pageNo);
                String extracted = stripper.getText(doc);
                if (extracted == null) extracted = "";
                String trimmed = extracted.trim();
                boolean clipped = trimmed.length() > MAX_PAGE_TEXT;
                if (clipped) {
                    warnings.add("TEXT_TRUNCATED");
                    trimmed = trimmed.substring(0, MAX_PAGE_TEXT);
                }
                String text = pageText(trimmed, warnings);
                boolean needsOcr = countAlnum(text) < 12;
                if (needsOcr) {
                    if (renderer == null) renderer = new PDFRenderer(doc);
                    PDRectangle box = doc.getPage(pageNo - 1).getCropBox();
                    float extent = box == null ? 842f : Math.max(box.getWidth(), box.getHeight());
                    if (!Float.isFinite(extent) || extent <= 0f) {
                        throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "文件不是可以读取的 PDF，或内容已损坏。");
                    }
                    float scale = Math.min(3f, 2100f / extent);
                    BufferedImage rendered = renderer.renderImage(pageNo - 1, scale, ImageType.RGB);
                    Path renderedPath = dir.resolve("page-" + pageNo + ".png");
                    ImageIO.write(rendered, "png", renderedPath.toFile());
                    pages.add(ocr(dir, renderedPath, pageNo, text, warnings, deadline));
                } else {
                    pages.add(new Page(pageNo, "pdf-text", text));
                }
            }
            return pages;
        } catch (InvalidPasswordException e) {
            throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "不接受受密码保护的 PDF。请先另存为未加密副本。");
        } catch (Problem e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.warn("内置 PDF 解析失败 ({})", e.getClass().getSimpleName());
            throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "文件不是可以读取的 PDF，或内容已损坏。");
        }
    }

    private static int countAlnum(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i))) {
                count++;
                if (count >= 12) return count;
            }
        }
        return count;
    }

    private static Problem missingPdf() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE,
                "尚未配置本地 PDF 解析器。请设置 GETJOBS_RESUME_PYTHON，指向已安装 pypdfium2 和 Pillow 的 Python。");
    }

    /**
     * 对单页或超长纵向简历 PNG/JPG 进行智能预处理与分段 OCR：
     * - 过宽图片等比缩至 2200 px 宽，并将透明背景合成白底以提升 Windows OCR 准确度；
     * - 超长纵向图片自动按带重叠区的条带切分（最多 8 段），合并时去除重叠区重复行。
     */
    private List<Page> readImagePages(Path dir, Path originalInput, BufferedImage image,
                                      List<String> warnings, long deadline) throws IOException {
        if (image == null) {
            return List.of(ocr(dir, originalInput, 1, "", warnings, deadline));
        }
        BufferedImage prepared = normalizeForOcr(image);
        int width = prepared.getWidth();
        int height = prepared.getHeight();
        if (height <= OCR_SINGLE_MAX_HEIGHT) {
            Path target = originalInput;
            if (prepared != image) {
                target = dir.resolve("normalized.png");
                ImageIO.write(prepared, "png", target.toFile());
            }
            return List.of(ocr(dir, target, 1, "", warnings, deadline));
        }

        // 确保切片数量不超过 MAX_PAGES（8 段）
        int maxAllowedHeight = OCR_SLICE_HEIGHT + (MAX_PAGES - 1) * (OCR_SLICE_HEIGHT - OCR_SLICE_OVERLAP);
        if (height > maxAllowedHeight) {
            double ratio = (double) maxAllowedHeight / height;
            int scaledW = Math.max(1, (int) Math.round(width * ratio));
            int scaledH = Math.max(1, maxAllowedHeight);
            prepared = scaleToWhiteRgb(prepared, scaledW, scaledH);
            width = prepared.getWidth();
            height = prepared.getHeight();
        }

        List<Page> pages = new ArrayList<>();
        int step = OCR_SLICE_HEIGHT - OCR_SLICE_OVERLAP;
        String previousText = "";
        int sliceIndex = 0;
        for (int y = 0; y < height && sliceIndex < MAX_PAGES; y += step) {
            int h = Math.min(OCR_SLICE_HEIGHT, height - y);
            if (h < 40 && sliceIndex > 0) break;
            sliceIndex++;
            BufferedImage strip = prepared.getSubimage(0, y, width, h);
            Path slicePath = dir.resolve("slice-" + sliceIndex + ".png");
            ImageIO.write(strip, "png", slicePath.toFile());
            Page page = ocr(dir, slicePath, sliceIndex, "", warnings, deadline);
            String deduped = sliceIndex == 1 ? page.text() : dedupeOverlapLines(previousText, page.text());
            previousText = page.text();
            pages.add(new Page(sliceIndex, page.method(), deduped));
            if (y + h >= height) break;
        }
        return pages.isEmpty() ? List.of(ocr(dir, originalInput, 1, "", warnings, deadline)) : pages;
    }

    private static BufferedImage normalizeForOcr(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        boolean hasAlpha = source.getColorModel().hasAlpha();
        if (width <= OCR_TARGET_WIDTH && !hasAlpha) {
            return source;
        }
        int targetW = Math.min(width, OCR_TARGET_WIDTH);
        int targetH = width > OCR_TARGET_WIDTH
                ? Math.max(1, (int) Math.round((double) height * targetW / width))
                : height;
        return scaleToWhiteRgb(source, targetW, targetH);
    }

    private static BufferedImage scaleToWhiteRgb(BufferedImage source, int targetW, int targetH) {
        BufferedImage canvas = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, targetW, targetH);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, targetW, targetH, null);
        } finally {
            g.dispose();
        }
        return canvas;
    }

    private static String dedupeOverlapLines(String previous, String current) {
        if (previous == null || previous.isBlank() || current == null || current.isBlank()) {
            return current == null ? "" : current;
        }
        List<String> prevLines = Arrays.stream(previous.split("\n")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        List<String> curLines = new ArrayList<>(Arrays.stream(current.split("\n")).map(String::trim).filter(s -> !s.isEmpty()).toList());
        int tailStart = Math.max(0, prevLines.size() - 5);
        List<String> tail = prevLines.subList(tailStart, prevLines.size());
        int skip = 0;
        while (skip < curLines.size() && skip < 4) {
            String candidate = curLines.get(skip).replaceAll("\\s+", "");
            boolean matched = tail.stream().anyMatch(t -> t.replaceAll("\\s+", "").equals(candidate));
            if (matched) {
                skip++;
            } else {
                break;
            }
        }
        return String.join("\n", curLines.subList(skip, curLines.size()));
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
        Tool result = run(List.of(shell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass", "-File",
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

    private static BufferedImage validateAndDecodeImage(byte[] bytes, String format) throws IOException {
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
                if (width < 1 || height < 1 || width > MAX_IMAGE_WIDTH || height > MAX_IMAGE_HEIGHT
                        || (long) width * height > MAX_IMAGE_PIXELS) {
                    throw problem(HttpStatus.UNPROCESSABLE_ENTITY,
                            "图片过大：宽不超过 6,000 像素，高不超过 24,000 像素，总面积不超过 6,000 万像素。");
                }
                BufferedImage decoded = reader.read(0);
                if (decoded == null) throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "无法解码这张图片。");
                return decoded;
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
