package com.getjobs.application.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import org.springframework.dao.OptimisticLockingFailureException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 五个定向入口共用同一份确认单：少一项、换一项都不受理其余岗位。 */
public final class DeliverySelection {
    private record Expected(String greeting, String revision) {}

    private final Map<Long, Expected> items = new LinkedHashMap<>();
    private final boolean manual;
    private final String confirmedRetry;

    private DeliverySelection(boolean manual, String confirmedRetry) {
        this.manual = manual;
        this.confirmedRetry = confirmedRetry;
    }

    public static DeliverySelection parse(Map<String, Object> body) {
        if (body == null || !(body.get("candidateIds") instanceof List<?> ids) || ids.isEmpty() || ids.size() > 300
                || (body.containsKey("manual") && !(body.get("manual") instanceof Boolean))
                || !(body.get("expectedGreetings") instanceof Map<?, ?> drafts) || ids.size() != drafts.size()
                || !(body.get("expectedReviews") instanceof Map<?, ?> reviews) || ids.size() != reviews.size()) {
            throw new IllegalArgumentException("请在当前页核对所选岗位、开场白及附件后重新提交。");
        }
        if (body.containsKey("confirmedRetry") && (ids.size() != 1
                || !(body.get("confirmedRetry") instanceof String proof) || !proof.matches("[a-f0-9]{64}"))) {
            throw new IllegalArgumentException("再次尝试必须单独核对一个岗位。");
        }
        var selection = new DeliverySelection(Boolean.TRUE.equals(body.get("manual")), (String) body.get("confirmedRetry"));
        for (Object id : ids) {
            if (!(id instanceof Integer || id instanceof Long) || ((Number) id).longValue() <= 0
                    || !(drafts.get(id.toString()) instanceof String draft)
                    || !(reviews.get(id.toString()) instanceof String revision) || !revision.matches("[a-f0-9]{64}")
                    || selection.items.put(((Number) id).longValue(), new Expected(draft, revision)) != null) {
                throw new IllegalArgumentException("岗位编号重复或核对信息不完整，请刷新后重新勾选。");
            }
        }
        return selection;
    }

    public List<JobMatchCandidateEntity> resolve(ResumeMatchService pool, String platform) {
        var rows = resolveMaterials(pool, platform);
        pool.checkRetryConfirmation(rows, confirmedRetry);
        return rows;
    }

    // 建批已消耗原防重版本。排队完成后仍核对全部材料，但不得以旧确认标识再建一批。
    List<JobMatchCandidateEntity> resolveMaterials(ResumeMatchService pool, String platform) {
        var ids = List.copyOf(items.keySet());
        var rows = manual ? pool.findCandidatesByIds(ids, true) : pool.findCandidatesByIds(ids);
        var checked = new LinkedHashMap<Long, JobMatchCandidateEntity>();
        for (var row : rows) {
            var expected = items.get(row.getId());
            var review = row.getDeliveryReview();
            if (expected == null || (platform != null && !platform.equals(row.getPlatform()))
                    || !matchesTarget(row, row.getJobUrl()) || review == null || review.blockedReason() != null
                    || !expected.revision().equals(review.revision()) || checked.put(row.getId(), row) != null) {
                throw stale();
            }
            ResumeMatchService.checkGreeting(row, expected.greeting());
        }
        if (checked.size() != items.size()) throw stale();
        return items.keySet().stream().map(checked::get).toList();
    }

    private static OptimisticLockingFailureException stale() {
        return new OptimisticLockingFailureException("所选岗位、门槛或投递材料已变化，本批未启动。请刷新后重新核对。");
    }

    /** 取得浏览器执行权时整批核对；之后只核对当前项，前面的岗位已经操作过。 */
    public static boolean readyForItem(ResumeMatchService pool, List<JobMatchCandidateEntity> batch, int index, String platform) {
        var item = batch.get(index);
        if (pool == null || item == null || !platform.equals(item.getPlatform()) || !matchesTarget(item, item.getJobUrl())) return false;
        if (index > 0 || batch.size() == 1) return pool.isSelectionCurrent(item);
        var expected = new LinkedHashMap<Long, JobMatchCandidateEntity.DeliveryReview>();
        for (var row : batch) {
            if (row == null || row.getId() == null || !platform.equals(row.getPlatform())
                    || row.getDeliveryReview() == null || row.getDeliveryReview().revision() == null
                    || row.getDeliveryReview().blockedReason() != null || !matchesTarget(row, row.getJobUrl())
                    || expected.put(row.getId(), row.getDeliveryReview()) != null) return false;
        }
        var ids = List.copyOf(expected.keySet());
        var rows = pool.isManualReviewCandidate(item) ? pool.findCandidatesByIds(ids, true) : pool.findCandidatesByIds(ids);
        for (var current : rows) {
            var review = expected.remove(current.getId());
            if (review == null || !review.equals(current.getDeliveryReview())) return false;
        }
        return expected.isEmpty();
    }

    /** 从实际详情地址独立取编号，不能用已选岗位的 encryptId 覆盖跳转后的编号。 */
    public static boolean matchesTarget(JobMatchCandidateEntity row, String url) {
        String key = CandidateIdentity.detailKey(row.getPlatform(), url);
        if (key == null || !key.equals(CandidateIdentity.detailKey(row.getPlatform(), row.getJobUrl()))) return false;
        if (row.getPostingKey() != null && row.getPostingKey().startsWith("id:") && !row.getPostingKey().equals(key)) return false;
        return !"boss".equals(row.getPlatform()) || row.getEncryptId() == null || row.getEncryptId().isBlank()
                || key.equals("id:" + row.getEncryptId());
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("无法核对材料，请检查本机运行环境。", unavailable);
        }
    }
}
