package com.getjobs.application.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.mapper.CandidateObservationQueries;
import com.getjobs.application.mapper.JobMatchCandidateMapper;
import com.getjobs.worker.common.JobRelevanceFilter;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** 分页前完成筛选；动态公司规则和 HR 原文复用原有判断，不把一页重排冒充全池排序。 */
public record CandidateView(String radar, String sort, String signal, Long round, String lane,
                            List<String> preferences, boolean strict, Integer commuteMax) {
    public CandidateView(String radar, String sort, String signal, Long round) {
        this(radar, sort, signal, round, "ALL", List.of(), false, null);
    }

    public static final CandidateView DEFAULT = new CandidateView("ALL", "SCORE", "ALL", null);

    public boolean valid() {
        return Set.of("ALL", "ROUND", "NEW", "CHANGED", "REPEAT", "CLOSED", "REOPENED", "UNKNOWN", "REPOST", "ACTION")
                .contains(radar) && Set.of("SCORE", "SEEN", "HR", "BLIND").contains(sort)
                && Set.of("ALL", "ACTIVE", "BLOCKED", "OUTSOURCE", "CLEAR").contains(signal)
                && Set.of("ALL", "READY", "VERIFY", "ACTED", "STALE", "ARCHIVED", "EXCLUDED").contains(lane)
                && (commuteMax == null || commuteMax >= 0 && commuteMax <= 360)
                && preferences.size() <= CandidateCare.KEYS.size() && CandidateCare.KEYS.containsAll(preferences)
                && preferences.stream().distinct().count() == preferences.size() && (round == null || round >= 0);
    }

    void filter(LambdaQueryWrapper<JobMatchCandidateEntity> query) {
        if (!valid()) throw new IllegalArgumentException("候选池筛选条件无效");
        if (round != null) CandidateObservationQueries.filterRound(query, round, radar);
        JobMatchCandidateMapper.filterLane(query, lane);
    }

    void order(QueryWrapper<JobMatchCandidateEntity> query) {
        switch (sort) {
            case "SEEN" -> CandidateObservationQueries.orderByObservation(query, round);
            case "BLIND" -> query.orderByAsc("id");
            default -> query.orderByDesc("score", "updated_at", "id");
        }
    }

    boolean needsSignals() {
        return !"ALL".equals(signal) || "HR".equals(sort) || gradeConditions() || checkEligibility();
    }

    private boolean gradeConditions() {
        return !preferences.isEmpty() || commuteMax != null;
    }

    private boolean checkEligibility() {
        return "READY".equals(lane) || "VERIFY".equals(lane);
    }

    private record Hit(long id, LocalDateTime activity, int matched) {}

    ResumeMatchService.CandidatePage signalPage(QueryWrapper<JobMatchCandidateEntity> view, JobMatchCandidateMapper mapper,
                                                 BossService boss, int page, int size, int minimum, boolean onlyDoubleRest,
                                                 Consumer<List<JobMatchCandidateEntity>> review) {
        var hits = new ArrayList<Hit>();
        // 分块核对，不把全池材料带回前端；命中列表只保留身份与排序值。
        if (gradeConditions() || checkEligibility() || onlyDoubleRest) JobMatchCandidateMapper.selectPoolFields(view);
        else view.select("id", "platform", "posting_key", "encrypt_id", "job_url", "company_name",
                "job_name", "jd_summary", JobMatchCandidateMapper.READ_DECISION + " AS decision");
        order(view);
        LocalDateTime cutoff = LocalDateTime.now().minusDays(7);
        for (int offset = 0; ; offset += 250) {
            var chunk = mapper.selectList(view.last("LIMIT 250 OFFSET " + offset));
            if (boss != null) boss.attachBossFacts(chunk);
            if (gradeConditions() || onlyDoubleRest) CandidateCare.attach(mapper, chunk, this);
            if (checkEligibility()) review.accept(chunk);
            for (var row : chunk) {
                if (checkEligibility()) {
                    boolean eligible = row.getRetryReview() == null && row.getDeliveryReview() != null
                            && row.getDeliveryReview().revision() != null;
                    if (eligible != "READY".equals(lane)) continue;
                }
                if (onlyDoubleRest && !CandidateCare.doubleRest(row)) continue;
                var care = row.getCare();
                if (strict && care != null && care.matched() != care.requested()) continue;
                var f = row.getBossFacts();
                boolean blocked = "SKIP_BLACKLIST".equals(row.getDecision()) || f != null && f.blacklistReason() != null;
                boolean outsourcing = "SKIP_OUTSOURCING".equals(row.getDecision()) || (f != null ? f.outsourcingReason() != null
                        : JobRelevanceFilter.findOutsourcingReason(row.getCompanyName(), row.getJobName(), row.getJdSummary()) != null);
                LocalDateTime activity = activeSince(f);
                boolean matches = switch (signal) {
                    case "BLOCKED" -> blocked;
                    case "OUTSOURCE" -> outsourcing;
                    case "CLEAR" -> !blocked && !outsourcing;
                    case "ACTIVE" -> activity != null && !activity.isBefore(cutoff);
                    default -> true;
                };
                if (matches) hits.add(new Hit(row.getId(), activity, care == null ? 0 : care.matched()));
            }
            if (chunk.size() < 250) break;
        }
        if ("HR".equals(sort)) hits.sort(Comparator.comparing(Hit::activity, Comparator.nullsLast(Comparator.reverseOrder())));
        if (gradeConditions()) hits.sort(Comparator.comparingInt(Hit::matched).reversed());
        int current = Math.min(page, Math.max(1, (hits.size() + size - 1) / size));
        var ids = hits.stream().skip((long) (current - 1) * size).limit(size).map(Hit::id).toList();
        List<JobMatchCandidateEntity> rows = new ArrayList<>();
        if (!ids.isEmpty()) {
            var selected = new QueryWrapper<JobMatchCandidateEntity>().in("id", ids);
            JobMatchCandidateMapper.selectPoolFields(selected);
            rows.addAll(mapper.selectList(selected));
            rows.sort(Comparator.comparingInt(row -> ids.indexOf(row.getId())));
            if (boss != null) boss.attachBossFacts(rows);
            CandidateRadar.attach(mapper, rows, round);
            CandidateCare.attach(mapper, rows, this);
        }
        return new ResumeMatchService.CandidatePage(rows, hits.size(), current, size, minimum);
    }

    // 保守估计活跃区间下界，仅用于排序。显示始终用采集时原文，不推断实时在线。
    static LocalDateTime activeSince(JobMatchCandidateEntity.BossFacts facts) {
        if (facts == null || facts.activity() == null || facts.observedAt() == null) return null;
        try {
            var at = LocalDateTime.parse(facts.observedAt());
            if (at.isAfter(LocalDateTime.now())) return null;
            String label = facts.activity().strip();
            if (label.matches("在线|当前在线|刚刚活跃|刚刚在线|刚刚")) return at;
            if (label.matches("(今天|今日|当日)(活跃|在线)")) return at.toLocalDate().atStartOfDay();
            if (label.matches("(昨天|昨日)(活跃|在线)")) return at.toLocalDate().minusDays(1).atStartOfDay();
            if ("本周活跃".equals(label)) return at.toLocalDate().minusDays(at.getDayOfWeek().getValue() - 1L).atStartOfDay();
            if (label.matches("(近一周|一周内)活跃")) return at.minusDays(7);
            var m = java.util.regex.Pattern.compile("([0-9]{1,3})(分钟|小时|天)(?:前|内)(?:活跃|在线)?").matcher(label);
            if (!m.matches()) return null;
            int n = Integer.parseInt(m.group(1));
            return switch (m.group(2)) {
                case "分钟" -> at.minusMinutes(n);
                case "小时" -> at.minusHours(n);
                default -> at.minusDays(n);
            };
        } catch (DateTimeException invalid) {
            return null;
        }
    }
}
