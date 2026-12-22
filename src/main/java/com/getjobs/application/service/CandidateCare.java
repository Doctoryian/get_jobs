package com.getjobs.application.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.entity.JobMatchCandidateEntity.Care;
import com.getjobs.application.entity.JobMatchCandidateEntity.Condition;
import com.getjobs.application.mapper.CandidateObservationQueries.CareData;
import com.getjobs.application.mapper.JobMatchCandidateMapper;
import com.getjobs.worker.common.JobConditions;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 只解释已有岗位材料。偏好不改模型分数、投递门槛或其他平台的规则。 */
final class CandidateCare {
    private CandidateCare() {}

    static final Set<String> KEYS = JobConditions.KEYS;

    static CareData input(long id, Map<String, Object> body) {
        if (id <= 0 || body == null || !body.keySet().equals(Set.of("revision", "archived", "commuteMinutes", "answers"))
                || !(body.get("revision") instanceof Integer rev) || rev < 0 || rev == Integer.MAX_VALUE
                || !(body.get("archived") instanceof Boolean archived) || !(body.get("answers") instanceof Map<?, ?> map)
                || body.get("commuteMinutes") != null && (!(body.get("commuteMinutes") instanceof Integer minutes)
                || minutes < 0 || minutes > 360)) throw new IllegalArgumentException("岗位偏好或通勤时间无效");
        List<String> yes = new ArrayList<>();
        List<String> no = new ArrayList<>();
        for (var entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !KEYS.contains(key) || !(entry.getValue() instanceof Boolean value)) {
                throw new IllegalArgumentException("请仅填写支持的岗位条件");
            }
            (value ? yes : no).add(key);
        }
        if (yes.contains("month14") && no.contains("month13") || yes.contains("fullFund") && no.contains("fund")) {
            throw new IllegalArgumentException("已核实的岗位条件相互冲突");
        }
        return new CareData(id, rev, archived, (Integer) body.get("commuteMinutes"), String.join(",", yes), String.join(",", no), false, null);
    }

    static void attach(JobMatchCandidateMapper mapper, List<JobMatchCandidateEntity> rows, CandidateView view) {
        if (rows.isEmpty()) return;
        Map<Long, CareData> data = new HashMap<>();
        for (var care : mapper.candidateCare(rows.stream().map(JobMatchCandidateEntity::getId).toList())) {
            data.put(care.id(), care);
        }
        for (var row : rows) {
            var saved = data.get(row.getId());
            if (saved == null) throw new IllegalStateException("候选记录已变化，请刷新后再试");
            var answers = new LinkedHashMap<String, Boolean>();
            for (String k : saved.yesKeys().split(",")) if (KEYS.contains(k)) answers.put(k, true);
            for (String k : saved.noKeys().split(",")) if (KEYS.contains(k)) answers.put(k, false);
            var conditions = JobConditions.extract(row.getSalary(), row.getJobName(), row.getCompanyName(),
                    row.getJdSummary(), row.getJdSource(), row.getMatchedEvidence());
            answers.forEach((key, yes) -> conditions.put(key, new Condition(yes ? "YES" : "NO", "USER", yes ? "本人已确认" : "本人已排除")));
            // 只做确定性的包含关系，不将“有公积金”外推为“足额”。
            imply(conditions, answers, "month14", "month13");
            imply(conditions, answers, "fullFund", "fund");
            int matched = 0;
            for (String key : view.preferences()) {
                if (JobConditions.yes(conditions, key)) matched++;
            }
            if (view.commuteMax() != null && saved.commuteMinutes() != null && saved.commuteMinutes() <= view.commuteMax()) matched++;
            row.setCare(new Care(saved.revision(), saved.archived() || saved.excluded(), saved.stale(), saved.commuteMinutes(), answers,
                    conditions, matched, view.preferences().size() + (view.commuteMax() == null ? 0 : 1),
                    saved.excluded(), Integer.valueOf(0).equals(row.getDelivered()) && row.getDeliveryTrace() == null
                            && !saved.stale()
                            && CandidateIdentity.verifiedKey(row) != null));
        }
    }

    private static void imply(Map<String, Condition> facts, Map<String, Boolean> answers, String stronger, String weaker) {
        if (Boolean.TRUE.equals(answers.get(stronger))) facts.put(weaker, facts.get(stronger));
        if (Boolean.FALSE.equals(answers.get(weaker))) facts.put(stronger, facts.get(weaker));
    }

    static boolean doubleRest(JobMatchCandidateEntity row) {
        var facts = row.getCare().conditions();
        if (facts.containsKey("rest")) return JobConditions.yes(facts, "rest");
        // 旧数据可能只剩结构化标签；不允许“非双休”或历史标签覆盖更新的反例。
        if (row.getBenefitTags() == null || row.getCompanyName() != null && row.getCompanyName().contains("双休")
                || row.getJdSummary() != null && row.getJdSummary().contains("双休")) return false;
        for (String tag : row.getBenefitTags().split("[，,]")) if ("双休".equals(tag.strip())) return true;
        return false;
    }
}
