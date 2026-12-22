package com.getjobs.application.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 平台内的单条招聘信息身份。与“同公司同方向”的跨平台提醒是两个不同概念。 */
final class CandidateIdentity {
    private static final Map<String, Pattern> DETAIL_PATHS = Map.of(
            "boss", Pattern.compile("^/job_detail/([\\w-]+)\\.html$"),
            "51job", Pattern.compile("/(\\d+)\\.html$"),
            "liepin", Pattern.compile("^/job/(\\d+)\\.shtml$"),
            "zhilian", Pattern.compile("^/jobdetail/([\\w-]+)\\.html?$")
    );
    private static final Pattern JOB_ID = Pattern.compile("(?:^|&)jobId=([\\w-]+)(?:&|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRACKING = Pattern.compile("(?i)(?:utm_\\w+|gclid|fbclid|from|trackingId)=.*");

    private CandidateIdentity() {}

    /** 定向操作只认能独立定位到一个岗位的详情页，列表和搜索链接不能靠查询参数冒充详情。 */
    static String detailKey(String platform, String url) {
        if (!ResumeMatchService.isAllowedPlatformJobUrl(platform, url)) return null;
        URI uri = URI.create(url.trim());
        if (!uri.normalize().equals(uri) || uri.getPort() != -1) return null;
        if ("boss".equals(platform) && !"www.zhipin.com".equalsIgnoreCase(uri.getHost())) return null;
        var pattern = DETAIL_PATHS.get(platform);
        if (pattern == null) return null;
        var match = pattern.matcher(uri.getRawPath());
        String id = match.find() ? match.group(1) : null;
        if (id == null && !("51job".equals(platform) && "/pc/jobdetail".equals(uri.getRawPath()))) return null;
        boolean parameter = false;
        for (String part : uri.getRawQuery() == null ? new String[0] : uri.getRawQuery().split("&")) {
            if (!part.regionMatches(true, 0, "jobId=", 0, 6)) continue;
            String value = part.substring(6);
            if (parameter || !value.matches("[\\w-]{1,128}") || (id != null && !id.equals(value))) return null;
            parameter = true;
            id = value;
        }
        return id == null || id.length() > 128 ? null : "id:" + id;
    }

    /** 永久排除不能依赖城市指纹、公司名或搜索页中的 jobId；详情与已存编号冲突时也不猜。 */
    static String verifiedKey(JobMatchCandidateEntity job) {
        String key = detailKey(job.getPlatform(), job.getJobUrl());
        if (key == null || job.getPostingKey() != null && !key.equals(job.getPostingKey())) return null;
        if ("boss".equals(job.getPlatform()) && job.getEncryptId() != null && !job.getEncryptId().isBlank()
                && !key.equals("id:" + job.getEncryptId())) return null;
        return key;
    }

    static String key(JobMatchCandidateEntity job, String platformId) {
        String id = "boss".equals(job.getPlatform()) ? job.getEncryptId() : platformId;
        if (id != null && id.trim().matches("[\\w-]{1,128}")) return "id:" + id.trim();
        String url = job.getJobUrl();
        if (ResumeMatchService.isAllowedPlatformJobUrl(job.getPlatform(), url)) {
            URI uri = URI.create(url.trim()).normalize();
            String path = uri.getRawPath();
            String query = uri.getRawQuery() == null ? "" : uri.getRawQuery();
            Pattern detail = DETAIL_PATHS.get(job.getPlatform());
            if (detail != null) {
                var match = detail.matcher(path);
                if (match.find()) return "id:" + match.group(1);
            }
            var jobId = JOB_ID.matcher(query);
            if (jobId.find()) return "id:" + jobId.group(1);
            String params = Arrays.stream(query.split("&"))
                    .filter(part -> !part.isBlank() && !TRACKING.matcher(part).matches())
                    .sorted().collect(Collectors.joining("&"));
            if (path.length() > 1 || !params.isEmpty()) {
                String canonical = uri.getHost().toLowerCase(Locale.ROOT) + path + "?" + params;
                return "url:" + AiService.sha256Hex(canonical);
            }
        }
        if (job.getLocation() == null || job.getLocation().isBlank()
                || job.getCompanyName().isBlank() || job.getJobName().isBlank()) return null;
        return "city:" + AiService.sha256Hex(String.join("\u0000", job.getCompanyName().trim(),
                job.getJobName().trim(), job.getLocation().trim()));
    }
}
