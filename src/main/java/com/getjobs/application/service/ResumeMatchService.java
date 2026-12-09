package com.getjobs.application.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.entity.AiEntity;
import com.getjobs.application.entity.BossConfigEntity;
import com.getjobs.application.entity.Job51ConfigEntity;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.entity.LiepinConfigEntity;
import com.getjobs.application.entity.ZhilianConfigEntity;
import com.getjobs.application.mapper.JobMatchCandidateMapper;
import com.getjobs.application.resume.ResumeImportData;
import com.getjobs.application.resume.ResumeImportStore;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.common.JobRelevanceFilter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 简历-岗位匹配中枢服务（v2.3.0）：
 * - 绑定已核对简历版本 & 多简历本地关键词重叠度自动路由（0 额外 AI Token 消耗）；
 * - 管理 AI 0-100 最低匹配分门槛、风控节奏预设（conservative / balanced / fast）、跨平台去重开关；
 * - 跨 4 平台同公司同类岗位已投判重（复用 RoleFamilyNormalizer）；
 * - 统一每日已投递额度记账（手动投递、勾选定向投递、定时投递单点累加防超额）；
 * - 一键拉黑公司（写入四平台共享黑名单并同步更新候选池状态）；
 * - 漏斗与关键词命中率统计报表、单岗 AI 深度诊断（定制开场白 / 缺失技能 / 面试追问）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeMatchService {

    public static final String KEY_RESUME_VERSION_ID = "MATCH_RESUME_VERSION_ID";
    public static final String KEY_MIN_SCORE = "MATCH_MIN_SCORE";
    public static final String KEY_AUTO_ROUTE_RESUME = "MATCH_AUTO_ROUTE_RESUME";
    public static final String KEY_CROSS_PLATFORM_DEDUP = "MATCH_CROSS_PLATFORM_DEDUP";
    public static final String KEY_PACE_PRESET = "DELIVERY_PACE_PRESET";
    public static final String KEY_TODAY_DATE = "SCHEDULE_TODAY_DATE";
    public static final String KEY_TODAY_COUNT = "SCHEDULE_TODAY_COUNT";

    private static final long DEDUP_CACHE_TTL_MS = 10_000L;
    private static final Pattern ASCII_TOKEN_PATTERN = Pattern.compile("[a-zA-Z][a-zA-Z0-9+#._-]{1,24}");
    private static final Pattern CJK_SEQ_PATTERN = Pattern.compile("[\\u4e00-\\u9fa5]{2,}");
    private static final Set<String> STOP_TOKENS = Set.of(
            "的", "和", "与", "及", "或", "在", "对", "为", "有", "了", "等", "是", "负责", "参与", "熟悉",
            "了解", "掌握", "具备", "良好", "相关", "经验", "以上", "优先", "工作", "岗位", "职责", "要求",
            "公司", "团队", "能力", "沟通", "协调", "项目", "开发", "系统", "技术", "工程师", "and", "the", "for", "with"
    );
    private static final Map<String, String> PLATFORM_LABELS = Map.of(
            "boss", "BOSS直聘",
            "liepin", "猎聘",
            "51job", "前程无忧",
            "zhilian", "智联招聘"
    );

    public record SelectedResume(String versionId, String label, String text) {}

    private final JobMatchCandidateMapper candidateMapper;
    private final ConfigService configService;
    private final AiService aiService;
    private final BossService bossService;
    private final LiepinService liepinService;
    private final Job51Service job51Service;
    private final ZhilianService zhilianService;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private ResumeImportStore resumeImportStore;

    @Autowired(required = false)
    private AccountRiskService accountRiskService;

    private volatile Map<String, String> deliveredKeyCache = Map.of();
    private volatile long deliveredKeyCacheAt = 0L;

    @PostConstruct
    public void ensureCandidateTable() {
        try {
            candidateMapper.createTableIfNotExists();
            Set<String> cols = new HashSet<>();
            List<Map<String, Object>> meta = candidateMapper.listTableColumns();
            if (meta != null) {
                for (Map<String, Object> row : meta) {
                    Object name = row.get("name");
                    if (name != null) cols.add(String.valueOf(name).toLowerCase(Locale.ROOT));
                }
            }
            if (!cols.contains("resume_version_id")) {
                safeAlter(candidateMapper::addResumeVersionIdColumn, "resume_version_id");
            }
            if (!cols.contains("resume_label")) {
                safeAlter(candidateMapper::addResumeLabelColumn, "resume_label");
            }
            if (!cols.contains("missing_skills")) {
                safeAlter(candidateMapper::addMissingSkillsColumn, "missing_skills");
            }
            if (!cols.contains("interview_tips")) {
                safeAlter(candidateMapper::addInterviewTipsColumn, "interview_tips");
            }
            if (!cols.contains("benefit_tags")) {
                safeAlter(candidateMapper::addBenefitTagsColumn, "benefit_tags");
            }
            if (!cols.contains("red_flag_tags")) {
                safeAlter(candidateMapper::addRedFlagTagsColumn, "red_flag_tags");
            }
            backfillMissingJobTags();
        } catch (Exception e) {
            log.warn("初始化/升级 gj_job_match_candidate 表失败: {}", e.getMessage());
        }
    }

    /** 0-Token 启动回填：为历史抓到的候选岗位一次性补齐福利/红旗标签，无需消耗任何 AI Token。 */
    private void backfillMissingJobTags() {
        try {
            LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
            q.isNull(JobMatchCandidateEntity::getBenefitTags)
                    .isNull(JobMatchCandidateEntity::getRedFlagTags);
            List<JobMatchCandidateEntity> rows = candidateMapper.selectList(q);
            if (rows == null || rows.isEmpty()) return;
            int tagged = 0;
            for (JobMatchCandidateEntity row : rows) {
                JobRelevanceFilter.JobTags tags = JobRelevanceFilter.extractJobTags(
                        row.getCompanyName(), row.getJobName(), row.getJdSummary());
                row.setBenefitTags(truncate(tags.benefitCsv(), 300));
                row.setRedFlagTags(truncate(tags.redFlagCsv(), 300));
                candidateMapper.updateById(row);
                if (!tags.benefitTags().isEmpty() || !tags.redFlagTags().isEmpty()) {
                    tagged++;
                }
            }
            log.info("gj_job_match_candidate 已 0-Token 回填 {} 条历史记录（命中福利/红旗标签 {} 条）", rows.size(), tagged);
        } catch (Exception e) {
            log.debug("回填历史候选福利/红旗标签跳过: {}", e.getMessage());
        }
    }

    private void safeAlter(Runnable ddl, String colName) {
        try {
            ddl.run();
            log.info("gj_job_match_candidate 已自动增量补齐列: {}", colName);
        } catch (Exception e) {
            log.debug("增量补齐列 {} 跳过: {}", colName, e.getMessage());
        }
    }

    // ==================== 统一策略与配置 ====================

    public int getMinScore() {
        String raw = configService.getConfigValue(KEY_MIN_SCORE);
        if (raw == null || raw.isBlank()) {
            return JobRelevanceFilter.DEFAULT_MIN_SCORE;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return Math.max(40, Math.min(95, val));
        } catch (NumberFormatException ignored) {
            return JobRelevanceFilter.DEFAULT_MIN_SCORE;
        }
    }

    public String getPacePreset() {
        return DeliverySafetyGuard.PacePreset.parse(configService.getConfigValue(KEY_PACE_PRESET)).code;
    }

    public DeliverySafetyGuard.PacePreset getPacePresetEnum() {
        return DeliverySafetyGuard.PacePreset.parse(configService.getConfigValue(KEY_PACE_PRESET));
    }

    public DeliverySafetyGuard createSafetyGuard(Integer maxPerRunOverride) {
        DeliverySafetyGuard guard = DeliverySafetyGuard.fromPreset(getPacePreset(), maxPerRunOverride);
        if (accountRiskService != null) {
            guard.withExternalCardClickTracker(
                    accountRiskService::getHourlyCardClickCount,
                    accountRiskService::recordHourlyCardClick
            );
        }
        return guard;
    }

    public boolean isAutoRouteResume() {
        String raw = configService.getConfigValue(KEY_AUTO_ROUTE_RESUME);
        return raw == null || raw.isBlank() || !"false".equalsIgnoreCase(raw.trim());
    }

    public boolean isCrossPlatformDedup() {
        String raw = configService.getConfigValue(KEY_CROSS_PLATFORM_DEDUP);
        return raw == null || raw.isBlank() || !"false".equalsIgnoreCase(raw.trim());
    }

    public synchronized int getTodayDeliveredCount() {
        return getTodayDeliveredCount(LocalDate.now().toString());
    }

    public synchronized int getTodayDeliveredCount(String today) {
        String storedDate = configService.getConfigValue(KEY_TODAY_DATE);
        if (storedDate == null || !today.equals(storedDate.trim())) {
            return 0;
        }
        String raw = configService.getConfigValue(KEY_TODAY_COUNT);
        if (raw == null || raw.isBlank()) return 0;
        try {
            return Math.max(0, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /** 统一每日已投递记账（手动投递、勾选定向投递、定时任务共用，杜绝口径割裂与超额）。 */
    public synchronized int incrementTodayDeliveredCount(int delta) {
        String today = LocalDate.now().toString();
        return incrementTodayDeliveredCount(today, delta);
    }

    public synchronized int incrementTodayDeliveredCount(String today, int delta) {
        int current = getTodayDeliveredCount(today);
        if (delta <= 0) return current;
        int next = current + delta;
        configService.updateConfig(KEY_TODAY_DATE, today);
        configService.updateConfig(KEY_TODAY_COUNT, String.valueOf(next));
        if (accountRiskService != null) {
            for (int i = 0; i < Math.min(delta, 50); i++) {
                accountRiskService.recordHourlyDelivery();
            }
        }
        return next;
    }

    public int countPendingMatchedCandidates() {
        try {
            LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
            q.eq(JobMatchCandidateEntity::getDelivered, 0)
                    .eq(JobMatchCandidateEntity::getDecision, "MATCH");
            Long count = candidateMapper.selectCount(q);
            return count != null ? count.intValue() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public JobMatchCandidateEntity findCandidateById(Long id) {
        if (id == null) return null;
        return candidateMapper.selectById(id);
    }

    public String getBoundVersionId() {
        String saved = configService.getConfigValue(KEY_RESUME_VERSION_ID);
        if (saved != null && !saved.isBlank()) {
            return saved.trim();
        }
        if (resumeImportStore != null) {
            List<ResumeImportStore.VersionReference> recent = resumeImportStore.recentConfirmedVersions();
            if (!recent.isEmpty()) {
                return recent.get(0).versionId();
            }
        }
        return "";
    }

    /** 获取当前默认用于 AI 匹配的简历正文（优先读取绑定已核对版本并脱敏，回退到 ai.introduce）。 */
    public String getEffectiveResumeText() {
        String versionId = getBoundVersionId();
        if (resumeImportStore != null && !versionId.isBlank()) {
            Optional<ResumeImportData.Version> versionOpt = resumeImportStore.findConfirmedVersionById(versionId);
            if (versionOpt.isPresent()) {
                String built = buildResumeTextFromVersion(versionOpt.get());
                if (!built.isBlank()) {
                    return built;
                }
            }
        }
        AiEntity ai = aiService.getAiConfig();
        return ai != null && ai.getIntroduce() != null ? ai.getIntroduce().trim() : "";
    }

    /**
     * 多简历本地智能路由：
     * - 仅 1 份简历或关闭自动路由时，直接返回当前绑定简历（0 额外开销）；
     * - 存在 2+ 份已确认简历且开启自动路由时，基于技能与关键词重叠度毫秒级选出最契合当前 JD 的版本（0 额外 AI Token）。
     */
    public SelectedResume selectBestResumeForJob(String jobTitle, String jdText, String keyword) {
        String boundId = getBoundVersionId();
        if (resumeImportStore != null) {
            List<ResumeImportStore.VersionReference> refs = resumeImportStore.recentConfirmedVersions();
            if (refs != null && !refs.isEmpty()) {
                if (!isAutoRouteResume() || refs.size() == 1) {
                    String targetId = !boundId.isBlank() ? boundId : refs.get(0).versionId();
                    Optional<ResumeImportData.Version> found = resumeImportStore.findConfirmedVersionById(targetId);
                    if (found.isEmpty()) {
                        targetId = refs.get(0).versionId();
                        found = resumeImportStore.findConfirmedVersionById(targetId);
                    }
                    if (found.isPresent()) {
                        ResumeImportData.Version v = found.get();
                        String text = buildResumeTextFromVersion(v);
                        if (!text.isBlank()) {
                            return new SelectedResume(targetId, safeLabel(v.label()), text);
                        }
                    }
                } else {
                    String targetText = String.join(" ",
                            jobTitle != null ? jobTitle : "",
                            keyword != null ? keyword : "",
                            jdText != null ? jdText : "");
                    SelectedResume best = null;
                    int bestScore = Integer.MIN_VALUE;
                    for (ResumeImportStore.VersionReference ref : refs) {
                        Optional<ResumeImportData.Version> opt = resumeImportStore.findConfirmedVersionById(ref.versionId());
                        if (opt.isEmpty()) continue;
                        ResumeImportData.Version v = opt.get();
                        String text = buildResumeTextFromVersion(v);
                        if (text.isBlank()) continue;
                        int score = computeOverlapScore(text, v.label(), targetText);
                        // 平分时略微倾向用户默认绑定版本
                        if (ref.versionId().equals(boundId)) score += 1;
                        if (score > bestScore) {
                            bestScore = score;
                            best = new SelectedResume(ref.versionId(), safeLabel(v.label()), text);
                        }
                    }
                    if (best != null) {
                        return best;
                    }
                }
            }
        }
        return new SelectedResume("", "AI 简历简介", getEffectiveResumeText());
    }

    /** 轻量本地关键词/技能重叠度打分（ASCII 技术词权重高 + 中文 2-3 字词项 + 简历版本名命中加权）。 */
    public static int computeOverlapScore(String resumeText, String resumeLabel, String jobText) {
        if (resumeText == null || resumeText.isBlank() || jobText == null || jobText.isBlank()) {
            return 0;
        }
        Set<String> jobTokens = extractTokens(jobText);
        if (jobTokens.isEmpty()) return 0;

        Set<String> resumeTokens = extractTokens(resumeText);
        int score = 0;
        for (String tok : jobTokens) {
            if (resumeTokens.contains(tok)) {
                score += tok.matches("^[a-z0-9+#._-]+$") ? 6 : 3;
            }
        }
        if (resumeLabel != null && !resumeLabel.isBlank()) {
            String jobLower = jobText.toLowerCase(Locale.ROOT);
            for (String lTok : extractTokens(resumeLabel)) {
                if (jobLower.contains(lTok)) {
                    score += 10;
                }
            }
        }
        return score;
    }

    static Set<String> extractTokens(String raw) {
        Set<String> tokens = new HashSet<>();
        if (raw == null || raw.isBlank()) return tokens;
        String lower = raw.toLowerCase(Locale.ROOT);
        Matcher am = ASCII_TOKEN_PATTERN.matcher(lower);
        while (am.find()) {
            String t = am.group();
            if (t.length() >= 2 && !STOP_TOKENS.contains(t)) {
                tokens.add(t);
            }
        }
        Matcher cm = CJK_SEQ_PATTERN.matcher(raw);
        while (cm.find()) {
            String seq = cm.group();
            int len = Math.min(seq.length(), 40);
            for (int i = 0; i <= len - 2; i++) {
                String bi = seq.substring(i, i + 2);
                if (!STOP_TOKENS.contains(bi)) tokens.add(bi);
                if (i <= len - 3) {
                    tokens.add(seq.substring(i, i + 3));
                }
            }
        }
        return tokens;
    }

    public Map<String, Object> getProfile() {
        Map<String, Object> res = new LinkedHashMap<>();
        String boundId = getBoundVersionId();
        int minScore = getMinScore();
        DeliverySafetyGuard.PacePreset pace = getPacePresetEnum();
        List<Map<String, Object>> versions = new ArrayList<>();
        if (resumeImportStore != null) {
            for (ResumeImportStore.VersionReference ref : resumeImportStore.recentConfirmedVersions()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", ref.versionId());
                item.put("sourceId", ref.sourceId());
                item.put("label", ref.label());
                item.put("createdAt", ref.createdAt());
                resumeImportStore.findConfirmedVersionById(ref.versionId()).ifPresent(v -> {
                    Map<String, String> f = v.fields() != null ? v.fields() : Map.of();
                    item.put("summaryPreview", truncate(f.getOrDefault("summary", ""), 120));
                    item.put("skillsPreview", truncate(f.getOrDefault("skills", ""), 140));
                });
                versions.add(item);
            }
        }
        res.put("boundVersionId", boundId);
        res.put("minScore", minScore);
        res.put("pacePreset", pace.code);
        res.put("paceLabel", pace.label);
        res.put("maxCardClicksPerHour", pace.maxCardClicksPerHour);
        res.put("maxCardsPerKeyword", pace.maxCardsPerKeyword);
        res.put("maxSessionMinutes", pace.maxSessionMinutes);
        res.put("suppressFirstImgResume", pace.suppressFirstImgResume);
        res.put("autoRouteResume", isAutoRouteResume());
        res.put("crossPlatformDedup", isCrossPlatformDedup());
        res.put("todayDeliveredCount", getTodayDeliveredCount());
        res.put("pendingHighScoreCount", countPendingMatchedCandidates());
        res.put("aiFailClosed", aiService != null ? aiService.isAiFailClosed() : true);
        res.put("versions", versions);
        res.put("resumePreview", truncate(getEffectiveResumeText(), 240));
        return res;
    }

    public Map<String, Object> updateProfile(String versionId, Integer minScore) {
        return updateSettings(versionId, minScore, null, null, null);
    }

    public Map<String, Object> updateSettings(
            String versionId,
            Integer minScore,
            String pacePreset,
            Boolean autoRouteResume,
            Boolean crossPlatformDedup
    ) {
        if (minScore != null) {
            int clamped = Math.max(40, Math.min(95, minScore));
            configService.updateConfig(KEY_MIN_SCORE, String.valueOf(clamped));
        }
        if (pacePreset != null && !pacePreset.isBlank()) {
            DeliverySafetyGuard.PacePreset parsed = DeliverySafetyGuard.PacePreset.parse(pacePreset);
            configService.updateConfig(KEY_PACE_PRESET, parsed.code);
        }
        if (autoRouteResume != null) {
            configService.updateConfig(KEY_AUTO_ROUTE_RESUME, String.valueOf(autoRouteResume));
        }
        if (crossPlatformDedup != null) {
            configService.updateConfig(KEY_CROSS_PLATFORM_DEDUP, String.valueOf(crossPlatformDedup));
        }
        boolean syncedIntroduce = false;
        if (versionId != null) {
            String trimmed = versionId.trim();
            configService.updateConfig(KEY_RESUME_VERSION_ID, trimmed);
            if (!trimmed.isEmpty() && resumeImportStore != null) {
                Optional<ResumeImportData.Version> versionOpt = resumeImportStore.findConfirmedVersionById(trimmed);
                if (versionOpt.isPresent()) {
                    String resumeText = buildResumeTextFromVersion(versionOpt.get());
                    if (!resumeText.isBlank()) {
                        AiEntity existing = aiService.getAiConfig();
                        String existingPrompt = existing != null ? existing.getPrompt() : null;
                        aiService.saveOrUpdateAiConfig(resumeText, existingPrompt);
                        syncedIntroduce = true;
                    }
                }
            }
        }
        Map<String, Object> profile = getProfile();
        profile.put("syncedIntroduce", syncedIntroduce);
        return profile;
    }

    // ==================== 跨平台智能去重 ====================

    /**
     * 检查「同公司 + 同类岗位」是否已在任意平台（尤其是其他平台）投递过。
     * 若命中返回已投递平台中文名（如 "BOSS直聘"），未命中返回 null。
     */
    public String findDeliveredPlatformCrossPlatform(String currentPlatform, String company, String jobTitle) {
        if (!isCrossPlatformDedup()) return null;
        String key = RoleFamilyNormalizer.buildCompanyRoleKey(company, jobTitle);
        if (key == null || key.isBlank()) return null;
        Map<String, String> cache = getOrRefreshDeliveredCache();
        String deliveredPlatform = cache.get(key);
        if (deliveredPlatform == null) return null;
        if (currentPlatform != null && currentPlatform.equalsIgnoreCase(deliveredPlatform)) {
            return null; // 同平台去重由各平台自身逻辑负责，这里专防跨平台重复骚扰
        }
        return PLATFORM_LABELS.getOrDefault(deliveredPlatform, deliveredPlatform);
    }

    public void invalidateDeliveredCache() {
        this.deliveredKeyCacheAt = 0L;
    }

    private Map<String, String> getOrRefreshDeliveredCache() {
        long now = System.currentTimeMillis();
        if (now - deliveredKeyCacheAt < DEDUP_CACHE_TTL_MS && deliveredKeyCache != null) {
            return deliveredKeyCache;
        }
        Map<String, String> map = new HashMap<>();
        collectDeliveredRows(map, candidateMapper::listDeliveredFromCandidates);
        collectDeliveredRows(map, candidateMapper::listDeliveredFromBoss);
        collectDeliveredRows(map, candidateMapper::listDeliveredFromLiepin);
        collectDeliveredRows(map, candidateMapper::listDeliveredFromJob51);
        collectDeliveredRows(map, candidateMapper::listDeliveredFromZhilian);
        this.deliveredKeyCache = map;
        this.deliveredKeyCacheAt = now;
        return map;
    }

    private void collectDeliveredRows(Map<String, String> target, java.util.function.Supplier<List<Map<String, Object>>> supplier) {
        try {
            List<Map<String, Object>> rows = supplier.get();
            if (rows == null) return;
            for (Map<String, Object> row : rows) {
                if (row == null) continue;
                String p = row.get("platform") != null ? String.valueOf(row.get("platform")).trim().toLowerCase(Locale.ROOT) : "";
                String c = row.get("companyName") != null ? String.valueOf(row.get("companyName")) : "";
                String j = row.get("jobName") != null ? String.valueOf(row.get("jobName")) : "";
                String key = RoleFamilyNormalizer.buildCompanyRoleKey(c, j);
                if (key != null && !key.isBlank() && !p.isEmpty()) {
                    target.putIfAbsent(key, p);
                }
            }
        } catch (Exception e) {
            log.debug("读取跨平台去重数据跳过: {}", e.getMessage());
        }
    }

    // ==================== 一键拉黑公司 ====================

    public Map<String, Object> blacklistCompany(String companyName) {
        if (companyName == null || companyName.isBlank()) {
            throw new IllegalArgumentException("公司名称不能为空");
        }
        String clean = companyName.trim();
        boolean added = false;
        Set<String> existing = bossService.getBlackCompanies();
        if (!existing.contains(clean)) {
            added = bossService.addBlacklist("company", clean);
        }

        // 将候选池中该公司所有未投递记录同步标记为 SKIP_BLACKLIST
        int updatedCandidates = 0;
        try {
            LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
            q.eq(JobMatchCandidateEntity::getDelivered, 0);
            List<JobMatchCandidateEntity> allPending = candidateMapper.selectList(q);
            String needle = clean.toLowerCase(Locale.ROOT);
            LocalDateTime now = LocalDateTime.now();
            for (JobMatchCandidateEntity c : allPending) {
                String cn = c.getCompanyName() != null ? c.getCompanyName().trim().toLowerCase(Locale.ROOT) : "";
                if (!cn.isEmpty() && (cn.equals(needle) || cn.contains(needle) || needle.contains(cn))) {
                    c.setDecision("SKIP_BLACKLIST");
                    c.setRiskReason("已一键拉黑该公司（写入四平台共享黑名单）");
                    c.setUpdatedAt(now);
                    candidateMapper.updateById(c);
                    updatedCandidates++;
                }
            }
        } catch (Exception e) {
            log.warn("同步更新候选池拉黑状态失败: {}", e.getMessage());
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("companyName", clean);
        res.put("added", added);
        res.put("alreadyExisted", !added);
        res.put("updatedCandidates", updatedCandidates);
        return res;
    }

    // ==================== 漏斗与关键词命中率分析 ====================

    public Map<String, Object> getAnalytics(String platformFilter) {
        LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
        if (platformFilter != null && !platformFilter.isBlank() && !"all".equalsIgnoreCase(platformFilter)) {
            q.eq(JobMatchCandidateEntity::getPlatform, platformFilter.trim().toLowerCase(Locale.ROOT));
        }
        q.orderByDesc(JobMatchCandidateEntity::getScore).orderByDesc(JobMatchCandidateEntity::getUpdatedAt);
        List<JobMatchCandidateEntity> all = candidateMapper.selectList(q);
        if (all == null) all = List.of();

        int total = all.size();
        int delivered = 0;
        int matchPending = 0;
        int skipOutsourcing = 0;
        int skipBlacklist = 0;
        int skipDuplicate = 0;
        int skipAi = 0;
        int matchScoreSum = 0;
        int matchScoreCount = 0;

        Map<String, int[]> platformBuckets = new LinkedHashMap<>();
        for (String pk : List.of("boss", "liepin", "51job", "zhilian")) {
            platformBuckets.put(pk, new int[5]); // [total, matched, pending, delivered, intercepted]
        }
        Map<String, int[]> keywordBuckets = new LinkedHashMap<>(); // [total, matched, delivered, intercepted, scoreSum]
        List<JobMatchCandidateEntity> topPending = new ArrayList<>();

        for (JobMatchCandidateEntity c : all) {
            String p = c.getPlatform() != null ? c.getPlatform().trim().toLowerCase(Locale.ROOT) : "other";
            String dec = c.getDecision() != null ? c.getDecision().trim().toUpperCase(Locale.ROOT) : "";
            boolean isDelivered = c.getDelivered() != null && c.getDelivered() == 1;
            int score = c.getScore() != null ? c.getScore() : 0;
            boolean isMatch = "MATCH".equals(dec) || isDelivered;

            if (isDelivered) {
                delivered++;
            } else if ("MATCH".equals(dec)) {
                matchPending++;
                if (topPending.size() < 8) topPending.add(c);
            } else if ("SKIP_OUTSOURCING".equals(dec)) {
                skipOutsourcing++;
            } else if ("SKIP_BLACKLIST".equals(dec)) {
                skipBlacklist++;
            } else if ("SKIP_DUPLICATE".equals(dec)) {
                skipDuplicate++;
            } else {
                skipAi++;
            }

            if (isMatch && score > 0) {
                matchScoreSum += score;
                matchScoreCount++;
            }

            int[] pb = platformBuckets.computeIfAbsent(p, k -> new int[5]);
            pb[0]++;
            if (isMatch) pb[1]++;
            if (!isDelivered && "MATCH".equals(dec)) pb[2]++;
            if (isDelivered) pb[3]++;
            if (!isMatch) pb[4]++;

            String kw = (c.getKeyword() != null && !c.getKeyword().isBlank()) ? c.getKeyword().trim() : "未标记关键词";
            int[] kb = keywordBuckets.computeIfAbsent(kw, k -> new int[5]);
            kb[0]++;
            if (isMatch) kb[1]++;
            if (isDelivered) kb[2]++;
            if (!isMatch) kb[3]++;
            kb[4] += score;
        }

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("total", total);
        totals.put("matchPending", matchPending);
        totals.put("delivered", delivered);
        totals.put("skipOutsourcing", skipOutsourcing);
        totals.put("skipBlacklist", skipBlacklist);
        totals.put("skipDuplicate", skipDuplicate);
        totals.put("skipAi", skipAi);
        totals.put("intercepted", skipOutsourcing + skipBlacklist + skipDuplicate + skipAi);
        totals.put("avgMatchScore", matchScoreCount > 0 ? Math.round((double) matchScoreSum / matchScoreCount) : 0);
        totals.put("hitRate", total > 0 ? Math.round(((delivered + matchPending) * 1000.0) / total) / 10.0 : 0.0);

        List<Map<String, Object>> byPlatform = new ArrayList<>();
        for (Map.Entry<String, int[]> e : platformBuckets.entrySet()) {
            int[] b = e.getValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("platform", e.getKey());
            row.put("label", PLATFORM_LABELS.getOrDefault(e.getKey(), e.getKey()));
            row.put("total", b[0]);
            row.put("matched", b[1]);
            row.put("pending", b[2]);
            row.put("delivered", b[3]);
            row.put("intercepted", b[4]);
            row.put("hitRate", b[0] > 0 ? Math.round((b[1] * 1000.0) / b[0]) / 10.0 : 0.0);
            byPlatform.add(row);
        }

        List<Map<String, Object>> byKeyword = new ArrayList<>();
        for (Map.Entry<String, int[]> e : keywordBuckets.entrySet()) {
            int[] b = e.getValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("keyword", e.getKey());
            row.put("total", b[0]);
            row.put("matched", b[1]);
            row.put("delivered", b[2]);
            row.put("intercepted", b[3]);
            row.put("avgScore", b[0] > 0 ? Math.round((double) b[4] / b[0]) : 0);
            row.put("hitRate", b[0] > 0 ? Math.round((b[1] * 1000.0) / b[0]) / 10.0 : 0.0);
            byKeyword.add(row);
        }
        byKeyword.sort(Comparator
                .<Map<String, Object>>comparingInt(m -> ((Number) m.get("matched")).intValue()).reversed()
                .thenComparing(Comparator.<Map<String, Object>>comparingDouble(m -> ((Number) m.get("hitRate")).doubleValue()).reversed()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totals", totals);
        out.put("byPlatform", byPlatform);
        out.put("byKeyword", byKeyword);
        out.put("topPending", topPending);
        return out;
    }

    public List<JobMatchCandidateEntity> getTopPendingCandidates(int limit) {
        int safeLimit = Math.max(1, Math.min(20, limit));
        LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
        q.eq(JobMatchCandidateEntity::getDelivered, 0)
                .eq(JobMatchCandidateEntity::getDecision, "MATCH")
                .orderByDesc(JobMatchCandidateEntity::getScore)
                .orderByDesc(JobMatchCandidateEntity::getUpdatedAt)
                .last("LIMIT " + safeLimit);
        List<JobMatchCandidateEntity> res = candidateMapper.selectList(q);
        return res != null ? res : List.of();
    }

    // ==================== 单岗 AI 深度诊断与定制开场白 ====================

    public JobMatchCandidateEntity generateCandidateInsights(Long candidateId) {
        if (candidateId == null) {
            throw new IllegalArgumentException("候选岗位 ID 不能为空");
        }
        JobMatchCandidateEntity entity = candidateMapper.selectById(candidateId);
        if (entity == null) {
            throw new IllegalArgumentException("未找到该候选岗位记录");
        }
        String resumeText = "";
        String resumeLabel = entity.getResumeLabel();
        if (resumeImportStore != null && entity.getResumeVersionId() != null && !entity.getResumeVersionId().isBlank()) {
            Optional<ResumeImportData.Version> opt = resumeImportStore.findConfirmedVersionById(entity.getResumeVersionId());
            if (opt.isPresent()) {
                resumeText = buildResumeTextFromVersion(opt.get());
                resumeLabel = safeLabel(opt.get().label());
            }
        }
        if (resumeText.isBlank()) {
            SelectedResume selected = selectBestResumeForJob(entity.getJobName(), entity.getJdSummary(), entity.getKeyword());
            resumeText = selected.text();
            resumeLabel = selected.label();
            entity.setResumeVersionId(selected.versionId());
            entity.setResumeLabel(resumeLabel);
        }
        if (resumeText.isBlank()) {
            throw new IllegalStateException("请先导入并核对简历，或在 AI 配置中填写个人简介。");
        }

        String prompt = """
                你是资深技术招聘与求职辅导专家。请严格基于候选人真实简历与目标岗位信息（绝不编造候选人未做过的项目或技能），生成：
                1. greetingDraft：80-120字自然真诚、直击岗位痛点的中文打招呼开场白（可直接发给 HR/Boss，不要敬语套话堆砌）；
                2. missingSkills：2-4条差距/薄弱项与简短弥补话术，用中文分号或换行分隔；
                3. interviewTips：3条该岗位面试高频追问及回答切入点，用换行分隔（1. / 2. / 3.）。

                【候选人真实简历（版本：%s）】：
                %s

                【目标岗位】：
                平台：%s | 公司：%s | 岗位：%s | 薪资：%s | 城市：%s
                JD摘要：%s
                已有匹配亮点：%s

                请只输出一个合法 JSON 对象（不要 markdown 代码块）：
                {
                  "greetingDraft": "...",
                  "missingSkills": "...",
                  "interviewTips": "..."
                }
                """.formatted(
                safeLabel(resumeLabel),
                truncate(resumeText, 2200),
                PLATFORM_LABELS.getOrDefault(entity.getPlatform(), safeStr(entity.getPlatform())),
                safeStr(entity.getCompanyName()),
                safeStr(entity.getJobName()),
                safeStr(entity.getSalary()),
                safeStr(entity.getLocation()),
                truncate(safeStr(entity.getJdSummary()), 600),
                safeStr(entity.getMatchedEvidence())
        );

        String raw = aiService.sendRequest(prompt);
        Map<String, String> parsed = parseInsightsJson(raw, entity);
        entity.setGreetingDraft(truncate(parsed.get("greetingDraft"), 600));
        entity.setMissingSkills(truncate(parsed.get("missingSkills"), 600));
        entity.setInterviewTips(truncate(parsed.get("interviewTips"), 800));
        entity.setUpdatedAt(LocalDateTime.now());
        candidateMapper.updateById(entity);
        return entity;
    }

    public JobMatchCandidateEntity updateCandidateGreeting(Long candidateId, String greetingDraft) {
        if (candidateId == null) {
            throw new IllegalArgumentException("候选岗位 ID 不能为空");
        }
        JobMatchCandidateEntity entity = candidateMapper.selectById(candidateId);
        if (entity == null) {
            throw new IllegalArgumentException("未找到该候选岗位记录");
        }
        entity.setGreetingDraft(truncate(greetingDraft != null ? greetingDraft : "", 600));
        entity.setUpdatedAt(LocalDateTime.now());
        candidateMapper.updateById(entity);
        return entity;
    }

    public static Map<String, String> parseInsightsJson(String rawReply, JobMatchCandidateEntity entity) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawReply != null) {
            int s = rawReply.indexOf('{');
            int e = rawReply.lastIndexOf('}');
            if (s >= 0 && e > s) {
                try {
                    JSONObject obj = new JSONObject(rawReply.substring(s, e + 1));
                    out.put("greetingDraft", readFlexibleText(obj, "greetingDraft"));
                    out.put("missingSkills", readFlexibleText(obj, "missingSkills"));
                    out.put("interviewTips", readFlexibleText(obj, "interviewTips"));
                    if (!out.get("greetingDraft").isBlank()) {
                        return out;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        String job = entity != null ? safeStr(entity.getJobName()) : "该岗位";
        out.put("greetingDraft", "您好！看到贵司在招「" + job + "」，与我的项目履历与技术栈高度契合，可快速上手业务交付，期待进一步沟通并发送详细简历。");
        out.put("missingSkills", "建议对照完整 JD 核对行业细则与特定中间件经验，沟通时突出已有同类系统的落地成果。");
        out.put("interviewTips", "1. 重点准备最贴近该岗位的 1 个端到端项目复盘；\n2. 说明你在稳定性、效率提升或交付周期上的量化结果；\n3. 准备对贵司业务场景的理解与上手计划。");
        return out;
    }

    private static String readFlexibleText(JSONObject obj, String key) {
        Object val = obj.opt(key);
        if (val == null) return "";
        if (val instanceof JSONArray arr) {
            List<String> lines = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                String item = arr.optString(i, "").trim();
                if (!item.isEmpty()) lines.add(item);
            }
            return String.join("\n", lines);
        }
        return String.valueOf(val).trim();
    }

    // ==================== AI 推荐筛选与回填 ====================

    public Map<String, Object> recommendFilters(String versionId) {
        String resumeText;
        if (versionId != null && !versionId.isBlank() && resumeImportStore != null) {
            resumeText = resumeImportStore.findConfirmedVersionById(versionId.trim())
                    .map(ResumeMatchService::buildResumeTextFromVersion)
                    .filter(s -> !s.isBlank())
                    .orElseGet(this::getEffectiveResumeText);
        } else {
            resumeText = getEffectiveResumeText();
        }
        if (resumeText.isBlank()) {
            throw new IllegalStateException("请先导入并核对一份简历，或在 AI 配置中填写个人简介后再生成推荐。");
        }

        String prompt = """
                你是资深中文求职顾问，擅长根据候选人真实简历反推在 BOSS直聘 / 猎聘 / 51job / 智联招聘 上命中率最高、非外包的岗位搜索配置。
                严禁编造候选人未做过的技能或行业；避免过于宽泛的单字词（如仅写“Python”“AI工程师”会搜出大量测试、算法或外包岗）。

                【候选人真实简历】：
                %s

                请只输出一个合法 JSON 对象（不要 markdown 代码块或额外解释），格式如下：
                {
                  "tracks": [
                    {"name": "赛道名(10字内)", "reason": "为什么匹配简历(30字内)", "keywords": ["精确搜索词1", "精确搜索词2"]}
                  ],
                  "keywords": ["最推荐的5到6个跨平台搜索词"],
                  "blackJobs": ["建议屏蔽的6到10个不匹配岗位词，如测试、销售、产品经理、实习等"],
                  "suggestedSalaryMin": 12,
                  "suggestedSalaryMax": 25,
                  "sayHi": "80-120字基于真实履历的通用高转化打招呼语"
                }
                """.formatted(truncate(resumeText, 2400));

        String rawReply = aiService.sendRequest(prompt);
        return parseRecommendationJson(rawReply);
    }

    public Map<String, Object> applyRecommendations(
            String scope,
            List<String> keywords,
            List<String> blackJobs,
            Integer salaryMin,
            Integer salaryMax,
            String sayHi
    ) {
        List<String> cleanKeywords = sanitizeTerms(keywords, 8);
        List<String> cleanBlackJobs = sanitizeTerms(blackJobs, 20);
        String targetScope = scope == null || scope.isBlank() ? "all" : scope.trim().toLowerCase(Locale.ROOT);
        List<String> updatedPlatforms = new ArrayList<>();

        String keywordsJson;
        try {
            keywordsJson = objectMapper.writeValueAsString(cleanKeywords);
        } catch (Exception e) {
            throw new IllegalStateException("关键词序列化失败: " + e.getMessage(), e);
        }

        if ("all".equals(targetScope) || "boss".equals(targetScope)) {
            BossConfigEntity boss = new BossConfigEntity();
            if (!cleanKeywords.isEmpty()) boss.setKeywords(keywordsJson);
            if (salaryMin != null && salaryMin > 0) boss.setExpectedSalaryMin(salaryMin);
            if (salaryMax != null && salaryMax > 0) boss.setExpectedSalaryMax(salaryMax);
            if (sayHi != null && !sayHi.isBlank()) boss.setSayHi(sayHi.trim());
            bossService.saveOrUpdateFirstSelective(boss);
            updatedPlatforms.add("boss");
        }
        if ("all".equals(targetScope) || "liepin".equals(targetScope)) {
            LiepinConfigEntity lp = new LiepinConfigEntity();
            if (!cleanKeywords.isEmpty()) lp.setKeywords(keywordsJson);
            if (salaryMin != null && salaryMin > 0 && salaryMax != null && salaryMax >= salaryMin) {
                lp.setSalaryCode(salaryMin + "$" + Math.max(salaryMax, salaryMin + 5));
            }
            liepinService.saveOrUpdateFirstSelective(lp);
            updatedPlatforms.add("liepin");
        }
        if ("all".equals(targetScope) || "51job".equals(targetScope)) {
            Job51ConfigEntity j51 = new Job51ConfigEntity();
            if (!cleanKeywords.isEmpty()) j51.setKeywords(keywordsJson);
            job51Service.saveOrUpdateFirstSelective(j51);
            updatedPlatforms.add("51job");
        }
        if ("all".equals(targetScope) || "zhilian".equals(targetScope)) {
            ZhilianConfigEntity zl = new ZhilianConfigEntity();
            if (!cleanKeywords.isEmpty()) zl.setKeywords(keywordsJson);
            if (salaryMin != null && salaryMin > 0 && salaryMax != null && salaryMax >= salaryMin) {
                zl.setSalary((salaryMin * 1000) + "," + (salaryMax * 1000));
            }
            zhilianService.saveOrUpdateFirstSelective(zl);
            updatedPlatforms.add("zhilian");
        }

        int addedBlackJobs = 0;
        if (!cleanBlackJobs.isEmpty()) {
            Set<String> existing = bossService.getBlackJobs();
            for (String term : cleanBlackJobs) {
                if (!existing.contains(term) && bossService.addBlacklist("job", term)) {
                    addedBlackJobs++;
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("updatedPlatforms", updatedPlatforms);
        result.put("keywordCount", cleanKeywords.size());
        result.put("addedBlackJobs", addedBlackJobs);
        return result;
    }

    // ==================== 候选池 CRUD ====================

    /** 记录或更新候选岗位（按 platform + companyName + jobName 去重，保留已投递状态与已有诊断内容）。 */
    public JobMatchCandidateEntity recordCandidate(JobMatchCandidateEntity incoming) {
        if (incoming == null || incoming.getPlatform() == null || incoming.getCompanyName() == null || incoming.getJobName() == null) {
            return null;
        }
        try {
            LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
            q.eq(JobMatchCandidateEntity::getPlatform, incoming.getPlatform())
                    .eq(JobMatchCandidateEntity::getCompanyName, incoming.getCompanyName())
                    .eq(JobMatchCandidateEntity::getJobName, incoming.getJobName())
                    .last("LIMIT 1");
            JobMatchCandidateEntity existing = candidateMapper.selectOne(q);
            LocalDateTime now = LocalDateTime.now();
            if (existing != null) {
                existing.setKeyword(incoming.getKeyword());
                if (incoming.getSalary() != null && !incoming.getSalary().isBlank()) {
                    existing.setSalary(incoming.getSalary());
                }
                if (incoming.getLocation() != null && !incoming.getLocation().isBlank()) {
                    existing.setLocation(incoming.getLocation());
                }
                if (incoming.getJobUrl() != null && !incoming.getJobUrl().isBlank()) {
                    existing.setJobUrl(incoming.getJobUrl());
                }
                if (incoming.getEncryptId() != null && !incoming.getEncryptId().isBlank()) {
                    existing.setEncryptId(incoming.getEncryptId());
                }
                if (incoming.getJdSummary() != null && !incoming.getJdSummary().isBlank()) {
                    existing.setJdSummary(truncate(incoming.getJdSummary(), 600));
                }
                existing.setScore(incoming.getScore() != null ? incoming.getScore() : 0);
                existing.setDecision(incoming.getDecision());
                existing.setMatchedEvidence(truncate(incoming.getMatchedEvidence(), 300));
                existing.setRiskReason(truncate(incoming.getRiskReason(), 300));
                if (incoming.getGreetingDraft() != null && !incoming.getGreetingDraft().isBlank()) {
                    existing.setGreetingDraft(truncate(incoming.getGreetingDraft(), 600));
                }
                if (incoming.getResumeVersionId() != null && !incoming.getResumeVersionId().isBlank()) {
                    existing.setResumeVersionId(incoming.getResumeVersionId());
                }
                if (incoming.getResumeLabel() != null && !incoming.getResumeLabel().isBlank()) {
                    existing.setResumeLabel(truncate(incoming.getResumeLabel(), 120));
                }
                if (incoming.getMissingSkills() != null && !incoming.getMissingSkills().isBlank()) {
                    existing.setMissingSkills(truncate(incoming.getMissingSkills(), 600));
                }
                if (incoming.getInterviewTips() != null && !incoming.getInterviewTips().isBlank()) {
                    existing.setInterviewTips(truncate(incoming.getInterviewTips(), 800));
                }
                JobRelevanceFilter.JobTags autoTags = JobRelevanceFilter.extractJobTags(
                        existing.getCompanyName(), existing.getJobName(),
                        incoming.getJdSummary() != null && !incoming.getJdSummary().isBlank() ? incoming.getJdSummary() : existing.getJdSummary()
                );
                String bTags = (incoming.getBenefitTags() != null && !incoming.getBenefitTags().isBlank())
                        ? incoming.getBenefitTags() : autoTags.benefitCsv();
                String rTags = (incoming.getRedFlagTags() != null && !incoming.getRedFlagTags().isBlank())
                        ? incoming.getRedFlagTags() : autoTags.redFlagCsv();
                if (!bTags.isBlank()) existing.setBenefitTags(truncate(bTags, 300));
                if (!rTags.isBlank()) existing.setRedFlagTags(truncate(rTags, 300));
                if (incoming.getDelivered() != null && incoming.getDelivered() == 1) {
                    existing.setDelivered(1);
                    invalidateDeliveredCache();
                }
                existing.setUpdatedAt(now);
                candidateMapper.updateById(existing);
                return existing;
            }
            JobRelevanceFilter.JobTags autoTags = JobRelevanceFilter.extractJobTags(
                    incoming.getCompanyName(), incoming.getJobName(), incoming.getJdSummary());
            if (incoming.getBenefitTags() == null || incoming.getBenefitTags().isBlank()) {
                incoming.setBenefitTags(autoTags.benefitCsv());
            }
            if (incoming.getRedFlagTags() == null || incoming.getRedFlagTags().isBlank()) {
                incoming.setRedFlagTags(autoTags.redFlagCsv());
            }
            incoming.setJdSummary(truncate(incoming.getJdSummary(), 600));
            incoming.setMatchedEvidence(truncate(incoming.getMatchedEvidence(), 300));
            incoming.setRiskReason(truncate(incoming.getRiskReason(), 300));
            incoming.setGreetingDraft(truncate(incoming.getGreetingDraft(), 600));
            incoming.setResumeLabel(truncate(incoming.getResumeLabel(), 120));
            incoming.setMissingSkills(truncate(incoming.getMissingSkills(), 600));
            incoming.setInterviewTips(truncate(incoming.getInterviewTips(), 800));
            incoming.setBenefitTags(truncate(incoming.getBenefitTags(), 300));
            incoming.setRedFlagTags(truncate(incoming.getRedFlagTags(), 300));
            if (incoming.getScore() == null) incoming.setScore(0);
            if (incoming.getDelivered() == null) incoming.setDelivered(0);
            incoming.setCreatedAt(now);
            incoming.setUpdatedAt(now);
            candidateMapper.insert(incoming);
            if (incoming.getDelivered() == 1) invalidateDeliveredCache();
            return incoming;
        } catch (Exception e) {
            log.debug("记录候选岗位失败（不影响主流程）: {}", e.getMessage());
            return null;
        }
    }

    public void markDeliveredById(Long id) {
        if (id == null) return;
        JobMatchCandidateEntity entity = candidateMapper.selectById(id);
        if (entity != null) {
            entity.setDelivered(1);
            entity.setUpdatedAt(LocalDateTime.now());
            candidateMapper.updateById(entity);
            invalidateDeliveredCache();
        }
    }

    public void markDeliveredByJob(String platform, String companyName, String jobName) {
        if (platform == null || companyName == null || jobName == null) return;
        try {
            LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
            q.eq(JobMatchCandidateEntity::getPlatform, platform)
                    .eq(JobMatchCandidateEntity::getCompanyName, companyName)
                    .eq(JobMatchCandidateEntity::getJobName, jobName)
                    .last("LIMIT 1");
            JobMatchCandidateEntity existing = candidateMapper.selectOne(q);
            if (existing != null) {
                existing.setDelivered(1);
                existing.setUpdatedAt(LocalDateTime.now());
                candidateMapper.updateById(existing);
                invalidateDeliveredCache();
            }
        } catch (Exception e) {
            log.debug("标记候选岗位已投递失败: {}", e.getMessage());
        }
    }

    public List<JobMatchCandidateEntity> listCandidates(String platform, Integer minScore, Boolean onlyUndelivered) {
        return listCandidates(platform, minScore, onlyUndelivered, null, null);
    }

    public List<JobMatchCandidateEntity> listCandidates(
            String platform,
            Integer minScore,
            Boolean onlyUndelivered,
            String decisionFilter,
            String queryText
    ) {
        LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
        if (platform != null && !platform.isBlank() && !"all".equalsIgnoreCase(platform)) {
            q.eq(JobMatchCandidateEntity::getPlatform, platform.trim().toLowerCase(Locale.ROOT));
        }
        if (minScore != null && minScore > 0) {
            q.ge(JobMatchCandidateEntity::getScore, minScore);
        }
        if (Boolean.TRUE.equals(onlyUndelivered)) {
            q.eq(JobMatchCandidateEntity::getDelivered, 0);
        }
        if (decisionFilter != null && !decisionFilter.isBlank() && !"all".equalsIgnoreCase(decisionFilter)) {
            String df = decisionFilter.trim().toUpperCase(Locale.ROOT);
            if ("PENDING".equals(df)) {
                q.eq(JobMatchCandidateEntity::getDecision, "MATCH").eq(JobMatchCandidateEntity::getDelivered, 0);
            } else if ("DELIVERED".equals(df)) {
                q.eq(JobMatchCandidateEntity::getDelivered, 1);
            } else if ("INTERCEPTED".equals(df)) {
                q.ne(JobMatchCandidateEntity::getDecision, "MATCH").eq(JobMatchCandidateEntity::getDelivered, 0);
            } else {
                q.eq(JobMatchCandidateEntity::getDecision, df);
            }
        }
        if (queryText != null && !queryText.isBlank()) {
            String kw = queryText.trim();
            q.and(w -> w.like(JobMatchCandidateEntity::getCompanyName, kw)
                    .or().like(JobMatchCandidateEntity::getJobName, kw)
                    .or().like(JobMatchCandidateEntity::getKeyword, kw)
                    .or().like(JobMatchCandidateEntity::getLocation, kw));
        }
        q.orderByDesc(JobMatchCandidateEntity::getScore)
                .orderByDesc(JobMatchCandidateEntity::getUpdatedAt)
                .last("LIMIT 300");
        return candidateMapper.selectList(q);
    }

    public List<JobMatchCandidateEntity> findCandidatesByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return candidateMapper.selectByIds(ids);
    }

    public int clearCandidates(String platform) {
        LambdaQueryWrapper<JobMatchCandidateEntity> q = new LambdaQueryWrapper<>();
        if (platform != null && !platform.isBlank() && !"all".equalsIgnoreCase(platform)) {
            q.eq(JobMatchCandidateEntity::getPlatform, platform.trim().toLowerCase(Locale.ROOT));
        }
        int deleted = candidateMapper.delete(q);
        invalidateDeliveredCache();
        return deleted;
    }

    /** 将已核对简历版本拼装为脱敏结构化文本（刻意排除 fullName/phone/email）。 */
    public static String buildResumeTextFromVersion(ResumeImportData.Version version) {
        if (version == null || version.fields() == null) {
            return "";
        }
        Map<String, String> f = version.fields();
        StringBuilder sb = new StringBuilder();
        if (version.label() != null && !version.label().isBlank()) {
            sb.append("目标岗位版本：").append(version.label().trim()).append("\n");
        }
        appendField(sb, "求职方向", f.get("target"));
        appendField(sb, "个人简介", f.get("summary"));
        appendField(sb, "核心技能", f.get("skills"));
        appendField(sb, "项目与工作经历", f.get("evidence"));
        appendField(sb, "教育背景", f.get("education"));
        return sb.toString().trim();
    }

    public static Map<String, Object> parseRecommendationJson(String rawReply) {
        Map<String, Object> out = new LinkedHashMap<>();
        String jsonStr = null;
        if (rawReply != null) {
            int s = rawReply.indexOf('{');
            int e = rawReply.lastIndexOf('}');
            if (s >= 0 && e > s) {
                jsonStr = rawReply.substring(s, e + 1);
            }
        }
        if (jsonStr != null) {
            try {
                JSONObject obj = new JSONObject(jsonStr);
                List<Map<String, Object>> tracks = new ArrayList<>();
                JSONArray trackArr = obj.optJSONArray("tracks");
                if (trackArr != null) {
                    for (int i = 0; i < trackArr.length(); i++) {
                        JSONObject t = trackArr.optJSONObject(i);
                        if (t == null) continue;
                        Map<String, Object> tm = new LinkedHashMap<>();
                        tm.put("name", t.optString("name", "").trim());
                        tm.put("reason", t.optString("reason", "").trim());
                        tm.put("keywords", readStringArray(t.optJSONArray("keywords")));
                        tracks.add(tm);
                    }
                }
                out.put("tracks", tracks);
                out.put("keywords", readStringArray(obj.optJSONArray("keywords")));
                out.put("blackJobs", readStringArray(obj.optJSONArray("blackJobs")));
                out.put("suggestedSalaryMin", obj.optInt("suggestedSalaryMin", 12));
                out.put("suggestedSalaryMax", obj.optInt("suggestedSalaryMax", 25));
                out.put("sayHi", obj.optString("sayHi", "").trim());
                return out;
            } catch (Exception ignored) {
            }
        }
        out.put("tracks", List.of());
        out.put("keywords", List.of("业务系统开发", "实施开发工程师", "Python后端", "FastAPI", "AI应用开发"));
        out.put("blackJobs", List.of("测试", "QA", "销售", "产品经理", "人力资源", "实习", "外包", "OD"));
        out.put("suggestedSalaryMin", 12);
        out.put("suggestedSalaryMax", 25);
        out.put("sayHi", "");
        return out;
    }

    /** 校验定向投递目标 URL 必须属于对应平台合法 HTTPS 域名，防止非法跳转/SSRF。 */
    public static boolean isAllowedPlatformJobUrl(String platform, String rawUrl) {
        if (platform == null || rawUrl == null || rawUrl.isBlank()) return false;
        try {
            java.net.URI uri = java.net.URI.create(rawUrl.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost();
            if (host == null) return false;
            String h = host.toLowerCase(Locale.ROOT);
            return switch (platform.trim().toLowerCase(Locale.ROOT)) {
                case "boss" -> h.equals("www.zhipin.com") || h.endsWith(".zhipin.com");
                case "liepin" -> h.equals("www.liepin.com") || h.endsWith(".liepin.com");
                case "51job" -> h.equals("jobs.51job.com") || h.equals("www.51job.com") || h.equals("we.51job.com") || h.endsWith(".51job.com");
                case "zhilian" -> h.equals("www.zhaopin.com") || h.equals("jobs.zhaopin.com") || h.endsWith(".zhaopin.com");
                default -> false;
            };
        } catch (Exception e) {
            return false;
        }
    }

    public static String platformLabel(String platform) {
        if (platform == null) return "";
        return PLATFORM_LABELS.getOrDefault(platform.trim().toLowerCase(Locale.ROOT), platform);
    }

    private static List<String> readStringArray(JSONArray arr) {
        if (arr == null) return List.of();
        List<String> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            String v = arr.optString(i, "").trim();
            if (!v.isEmpty()) list.add(v);
        }
        return list;
    }

    private static List<String> sanitizeTerms(List<String> terms, int maxCount) {
        if (terms == null) return List.of();
        Set<String> set = new LinkedHashSet<>();
        for (String t : terms) {
            if (t == null) continue;
            String clean = t.trim();
            if (!clean.isEmpty() && clean.length() <= 40) {
                set.add(clean);
                if (set.size() >= maxCount) break;
            }
        }
        return new ArrayList<>(set);
    }

    private static void appendField(StringBuilder sb, String title, String val) {
        if (val != null && !val.isBlank()) {
            sb.append(title).append("：").append(val.trim()).append("\n");
        }
    }

    private static String safeLabel(String label) {
        return (label == null || label.isBlank()) ? "默认简历" : label.trim();
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }

    private static String truncate(String text, int max) {
        if (text == null) return "";
        String t = text.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }
}
