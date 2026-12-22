package com.getjobs.application.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.mapper.CandidateObservationQueries.CareData;
import com.getjobs.application.mapper.JobMatchCandidateMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 只认同一平台的明确岗位编号。与普通归档、公司黑名单、同类岗位过滤互相独立。 */
final class PostingExclusions {
    private PostingExclusions() {}

    static boolean contains(JobMatchCandidateMapper mapper, String platform, String key) {
        return key != null && key.startsWith("id:") && mapper.excludes(platform, key);
    }

    // 调用方持有任务启动锁及事务。只接收本机行号与版本，平台和岗位身份必须由服务器重新核对。
    static JobMatchCandidateEntity.Care change(JobMatchCandidateMapper mapper, long id, Map<String, Object> body) {
        if (id <= 0 || body == null || !body.keySet().equals(Set.of("revision", "excluded"))
                || !(body.get("revision") instanceof Integer revision) || revision < 0 || revision == Integer.MAX_VALUE
                || !(body.get("excluded") instanceof Boolean exclude)) {
            throw new IllegalArgumentException("岗位排除参数无效");
        }
        var row = mapper.selectById(id);
        String key = row == null ? null : CandidateIdentity.verifiedKey(row);
        if (key == null) throw new IllegalStateException("无法确认岗位编号");
        // 只在用户操作时查找旧版同岗记录；LIKE 只缩小范围，必须再用严格的详情身份逐条核对。
        var query = new LambdaQueryWrapper<JobMatchCandidateEntity>()
                .eq(JobMatchCandidateEntity::getPlatform, row.getPlatform())
                .and(q -> q.eq(JobMatchCandidateEntity::getPostingKey, key)
                        .or().like(JobMatchCandidateEntity::getJobUrl, key.substring(3)));
        var same = mapper.selectList(query).stream().filter(r -> key.equals(CandidateIdentity.verifiedKey(r))).toList();
        if (same.isEmpty() || same.stream().anyMatch(r -> !Integer.valueOf(0).equals(r.getDelivered())
                || r.getDeliveryTrace() != null || mapper.hasAction(r.getId()))) {
            throw new IllegalStateException("已有操作的岗位保留在历史中");
        }
        var current = mapper.candidateCare(same.stream().map(JobMatchCandidateEntity::getId).toList());
        // 排除后不会新增观察。过期只阻止新排除，解除排除不刷新观察时间，也不放开投递。
        if (current.size() != same.size() || current.stream().noneMatch(c -> c.id() == id && c.revision() == revision)
                || current.stream().anyMatch(c -> c.excluded() == exclude || c.revision() == Integer.MAX_VALUE
                        || (exclude && c.stale()))) {
            throw new IllegalStateException("岗位排除状态已变化");
        }
        for (var saved : current) {
            // 排除期间也设为归档，保留原有的材料、偏好和手动归档语义。
            var next = new CareData(saved.id(), saved.revision(), exclude || Boolean.TRUE.equals(saved.archivedBeforeExclusion()),
                    saved.commuteMinutes(), saved.yesKeys(), saved.noKeys(), saved.stale(), null);
            int changed = saved.revision() == 0 ? mapper.createCare(next) : mapper.updateCare(next);
            if (changed != 1) throw new IllegalStateException("岗位条件已变化");
            int affected = exclude ? mapper.exclude(saved.id(), row.getPlatform(), key, saved.archived())
                    : mapper.restore(saved.id());
            if (affected != 1) throw new IllegalStateException("未能更新岗位排除状态");
        }
        CandidateCare.attach(mapper, List.of(row), CandidateView.DEFAULT);
        return row.getCare();
    }
}
