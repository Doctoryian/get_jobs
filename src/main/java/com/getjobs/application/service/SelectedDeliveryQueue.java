package com.getjobs.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import org.springframework.dao.OptimisticLockingFailureException;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * 最近一批勾选任务的本机检查点。由 ResumeMatchService 串行更新，和额度占位同一 SQLite 事务。
 * 不保存简历、话术、网址、账号或页面原文。只有 WAITING 能参加下一次本人确认。
 */
public final class SelectedDeliveryQueue {
    static final String KEY = "SELECTED_DELIVERY_BATCH";
    private static final Set<String> PLATFORMS = Set.of("boss", "liepin", "51job", "zhilian");
    private final ConfigService config;
    private final ObjectMapper json;

    SelectedDeliveryQueue(ConfigService config, ObjectMapper json) {
        this.config = config;
        this.json = json;
    }

    public enum State {
        WAITING, CHECKING, UNCERTAIN, TEXT_UNCERTAIN, DEFERRED, REVIEWED, INITIATED, CONFIRMED, PARTIAL, SKIPPED, REJECTED, ENDED;

        boolean pending() { return this == UNCERTAIN || this == TEXT_UNCERTAIN; }
        boolean unfinished() { return this == WAITING || this == CHECKING; }
        boolean settled() { return this == INITIATED || this == CONFIRMED || this == PARTIAL || this == SKIPPED
                || this == REJECTED || this == DEFERRED; }
    }

    public enum Reason {
        NONE, EXPERIENCE, EDUCATION, QUALIFICATION, CLOSED, ALREADY, FILTERED, ATTACHMENT_DECLINED, IMAGE, TEXT, APPLICATION,
        PLATFORM_TEXT, PLATFORM_IMAGE, ENTRY_UNVERIFIED, TEXT_UNVERIFIED, IMAGE_UNVERIFIED, PLATFORM_NO_IMAGE, PLATFORM_IMAGE_UNVERIFIED;

        public boolean refusal() { return this == EXPERIENCE || this == EDUCATION || this == QUALIFICATION; }
        boolean canDeferAfter(Reason previous) {
            return switch (this) {
                case ENTRY_UNVERIFIED -> previous == NONE;
                case TEXT_UNVERIFIED, IMAGE_UNVERIFIED -> previous == TEXT;
                case PLATFORM_NO_IMAGE, PLATFORM_IMAGE_UNVERIFIED -> previous == PLATFORM_TEXT;
                default -> false;
            };
        }
    }

    private static String family(JobMatchCandidateEntity row) {
        String role = RoleFamilyNormalizer.normalizeRoleFamily(row.getJobName());
        String key = role.length() < 2 ? "id:" + row.getId() : "role:" + role;
        return DeliverySelection.digest((row.getPlatform() + ":" + key).getBytes(StandardCharsets.UTF_8));
    }

    /** 仅保留同平台、同岗位方向的核对点，既不保存反馈原文，也不改原评分或黑名单。 */
    record Hint(String family, Reason reason, String day) {
        Hint {
            if (!family.matches("[a-f0-9]{64}") || !reason.refusal()) throw damaged();
            LocalDate.parse(day);
        }
        boolean recent() {
            var date = LocalDate.parse(day);
            var now = LocalDate.now();
            return !date.isAfter(now) && date.isAfter(now.minusDays(30));
        }
    }

    record Entry(long candidateId, String platform, String revision, String family, State state, Reason reason,
                 String attemptedAt) {
        Entry change(State next, Reason why) { return new Entry(candidateId, platform, revision, family, next, why, attemptedAt); }
        boolean beforeAttempt() {
            return "boss".equals(platform) && reason == Reason.ENTRY_UNVERIFIED && attemptedAt == null;
        }
        boolean validState() {
            if (attemptedAt != null) {
                LocalDateTime.parse(attemptedAt);
                return (state == State.DEFERRED || state == State.REVIEWED) && platform.equals("boss")
                        && (reason.canDeferAfter(Reason.NONE) || reason.canDeferAfter(Reason.TEXT)
                        || reason.canDeferAfter(Reason.PLATFORM_TEXT));
            }
            return switch (state) {
                case DEFERRED -> platform.equals("boss") && reason == Reason.ENTRY_UNVERIFIED;
                case REJECTED -> reason.refusal();
                case SKIPPED -> reason == Reason.ALREADY || reason == Reason.FILTERED || reason == Reason.CLOSED;
                case TEXT_UNCERTAIN -> platform.equals("boss") && (reason == Reason.TEXT || reason == Reason.IMAGE
                        || reason == Reason.PLATFORM_TEXT || reason == Reason.PLATFORM_IMAGE
                        || reason == Reason.ATTACHMENT_DECLINED);
                case PARTIAL -> platform.equals("boss") && reason == Reason.ATTACHMENT_DECLINED;
                case UNCERTAIN -> reason == Reason.NONE || reason == Reason.APPLICATION
                        && (platform.equals("51job") || platform.equals("zhilian"));
                case CONFIRMED -> (reason == Reason.IMAGE || reason == Reason.PLATFORM_IMAGE) && platform.equals("boss")
                        || reason == Reason.APPLICATION && (platform.equals("51job") || platform.equals("zhilian"));
                case INITIATED -> reason == Reason.NONE || (reason == Reason.TEXT || reason == Reason.PLATFORM_TEXT) && platform.equals("boss");
                case REVIEWED -> reason == Reason.NONE
                        || platform.equals("boss") && reason == Reason.ENTRY_UNVERIFIED
                        || platform.equals("boss") && (reason == Reason.TEXT || reason == Reason.IMAGE
                        || reason == Reason.PLATFORM_TEXT || reason == Reason.PLATFORM_IMAGE
                        || reason == Reason.ATTACHMENT_DECLINED)
                        || reason == Reason.APPLICATION && (platform.equals("51job") || platform.equals("zhilian"));
                default -> reason == Reason.NONE;
            };
        }
        boolean matches(JobMatchCandidateEntity row) {
            return row != null && Objects.equals(row.getId(), candidateId) && platform.equals(row.getPlatform())
                    && row.getDeliveryReview() != null && revision.equals(row.getDeliveryReview().revision());
        }
    }

    record Batch(String id, long version, String startedAt, String reservation, List<Entry> items, List<Hint> hints,
                 Set<Long> reviewedIds, Set<Long> beforeAttemptIds) {
        Batch {
            if (!UUID.fromString(id).toString().equals(id) || hints.size() > 30) throw damaged();
            hints = List.copyOf(hints);
            reviewedIds = Set.copyOf(reviewedIds);
            if (reviewedIds.stream().anyMatch(value -> value < 1 || value > 9_007_199_254_740_991L)) throw damaged();
            // 旧版没有 beforeAttemptIds；缺字段时无法证明“从未点击”，必须保守保护，不能凭当前状态推断历史。
            if (beforeAttemptIds == null) beforeAttemptIds = Set.of();
            beforeAttemptIds = Set.copyOf(beforeAttemptIds);
            if (!reviewedIds.containsAll(beforeAttemptIds)) throw damaged();
            LocalDateTime.parse(startedAt);
            if (version < 1 || version > 9_007_199_254_740_991L || items.isEmpty() || items.size() > 300) throw damaged();
            items = List.copyOf(items);
            Set<Long> ids = new HashSet<>();
            int pending = 0;
            for (Entry item : items) {
                if (!ids.add(item.candidateId()) || item.candidateId() < 1 || item.candidateId() > 9_007_199_254_740_991L
                        || !PLATFORMS.contains(item.platform()) || !item.revision().matches("[a-f0-9]{64}")
                        || !item.family().matches("[a-f0-9]{64}") || item.state() == null
                        || item.reason() == null || !item.validState()) throw damaged();
                if (item.state().pending()) pending++;
                if (item.state() == State.REVIEWED && !item.beforeAttempt() && beforeAttemptIds.contains(item.candidateId()))
                    throw damaged();
            }
            if (reservation != null && !UUID.fromString(reservation).toString().equals(reservation)) throw damaged();
            if (pending != (reservation == null ? 0 : 1)) throw damaged();
        }

        Batch change(long candidate, String hold, UnaryOperator<Entry> edit) {
            List<Entry> next = new ArrayList<>(items);
            for (int i = 0; i < next.size(); i++) {
                Entry entry = next.get(i);
                if (entry.candidateId() == candidate) {
                    Entry changed = edit.apply(entry);
                    next.set(i, changed);
                    List<Hint> history = hints;
                    if (changed.state() == State.REJECTED) {
                        history = new ArrayList<>();
                        history.add(new Hint(changed.family(), changed.reason(), LocalDate.now().toString()));
                        history.addAll(hints.stream().filter(Hint::recent)
                                .filter(h -> !h.family().equals(changed.family())).limit(29).toList());
                    }
                    // 解除占位不等于确定未发出。替换批次也不能让定时任务重试这个编号。
                    var protectedIds = new HashSet<>(reviewedIds);
                    var before = new HashSet<>(beforeAttemptIds);
                    switch (changed.state()) {
                        case REVIEWED -> {
                            protectedIds.add(candidate);
                            before.remove(candidate);
                        }
                        case INITIATED, CONFIRMED, PARTIAL -> {
                            protectedIds.remove(candidate);
                            before.remove(candidate);
                        }
                        default -> { /* 未操作或仍未确认，保留既有保护 */ }
                    }
                    return new Batch(id, version + 1, startedAt, hold, next, history, protectedIds, before);
                }
            }
            throw stale();
        }

        List<Entry> waiting() { return items.stream().filter(e -> e.state() == State.WAITING).toList(); }
        boolean unfinished() { return items.stream().anyMatch(e -> e.state().unfinished()); }
        boolean needsReview() { return items.stream().anyMatch(e -> e.state() == State.DEFERRED); }

        boolean protects(Long candidateId) {
            return reviewedIds.contains(candidateId) || items.stream().anyMatch(e -> e.candidateId() == candidateId
                    && (e.state() == State.WAITING || e.state() == State.CHECKING || e.state().pending()
                    || e.state() == State.DEFERRED || e.state() == State.REVIEWED || e.state() == State.REJECTED));
        }
    }

    public record Item(long candidateId, String platform, State state, Reason reason, String jobName, String companyName,
                       String attemptedAt, boolean beforeAttempt) {}
    public record View(String id, long version, String startedAt, List<Item> items) {}
    public record Reference(String batchId, long version) {
        public static Reference parse(Map<String, Object> body) {
            if (!(body.get("batchId") instanceof String id) || id.length() != 36
                    || !(body.get("version") instanceof Number n) || !(n instanceof Long || n instanceof Integer)
                    || n.longValue() <= 0) throw new IllegalArgumentException("缺少本批核对信息");
            return new Reference(UUID.fromString(id).toString(), n.longValue());
        }
    }

    public record Review(String batchId, long version, List<JobMatchCandidateEntity> items, List<Long> blockedIds) {}

    private static IllegalStateException damaged() { return new IllegalStateException("定向任务记录异常，请先核对本机数据"); }
    private static OptimisticLockingFailureException stale() {
        return new OptimisticLockingFailureException("定向任务已变化，请刷新核对");
    }

    Batch load() {
        String raw = config.getConfigValue(KEY);
        if (raw == null) return null;
        try {
            if (raw.length() > 128_000) throw damaged();
            return Objects.requireNonNull(json.readerFor(Batch.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(raw));
        } catch (JsonProcessingException | RuntimeException failure) {
            throw damaged();
        }
    }

    String advice(JobMatchCandidateEntity row) {
        Batch batch = load();
        if (batch == null || batch.hints().isEmpty() || row.getPlatform() == null) return null;
        String family = family(row);
        return batch.hints().stream().filter(h -> h.family().equals(family) && h.recent()).findFirst().map(h -> {
            var focus = switch (h.reason()) {
                case EXPERIENCE -> "工作经历、实际职责和年限要求";
                case EDUCATION -> "学历、专业与岗位硬性要求";
                case QUALIFICATION -> "任职资质与必要证书";
                default -> throw damaged();
            };
            return "核对方向：" + focus + "。仅作提醒，不代表本岗不符；缺少证据请标为待核实，不得据此扣分或虚构经历。";
        }).orElse(null);
    }

    private String encode(Batch batch) {
        try {
            String encoded = json.writeValueAsString(batch);
            if (encoded.length() > 128_000) throw new IllegalStateException("定向记录已满，未开始操作，请先整理候选记录");
            return encoded;
        } catch (JsonProcessingException failure) {
            throw damaged();
        }
    }

    private void save(Batch batch) {
        if (!config.updateConfig(KEY, encode(batch))) throw damaged();
    }

    void start(List<JobMatchCandidateEntity> rows) {
        Batch previous = load();
        if (previous != null && (previous.unfinished() || previous.reservation() != null || previous.needsReview())) {
            throw new OptimisticLockingFailureException("请先核实待确认项、继续或结束未完成的定向任务");
        }
        var batch = new Batch(UUID.randomUUID().toString(), 1, LocalDateTime.now().withNano(0).toString(), null,
                rows.stream().map(row -> new Entry(row.getId(), row.getPlatform(), row.getDeliveryReview().revision(),
                        family(row), State.WAITING, Reason.NONE, null)).toList(),
                previous == null ? List.of() : previous.hints().stream().filter(Hint::recent).toList(),
                previous == null ? Set.of() : previous.reviewedIds(),
                previous == null ? Set.of() : previous.beforeAttemptIds());
        save(batch);
        rows.forEach(row -> row.setSelectedBatchId(batch.id()));
    }

    private Batch current(JobMatchCandidateEntity row) {
        Batch batch = load();
        if (batch == null || !batch.id().equals(row.getSelectedBatchId()) || batch.reservation() != null) throw stale();
        return batch;
    }

    Batch require(Reference ref) {
        Batch batch = requireUnfinished(ref);
        if (batch.waiting().isEmpty()) throw stale();
        return batch;
    }

    private Batch requireUnfinished(Reference ref) {
        Batch batch = load();
        if (batch == null || !batch.id().equals(ref.batchId()) || batch.version() != ref.version()
                || batch.reservation() != null || !batch.unfinished()) throw stale();
        return batch;
    }

    void resume(Reference ref, List<JobMatchCandidateEntity> rows) {
        var batch = require(ref);
        // 只接受原顺序的未开始子集。确认单不可夹带已操作、新增、材料变化或不同平台的岗位。
        int next = 0;
        for (var item : batch.waiting()) {
            if (next < rows.size() && item.matches(rows.get(next))) next++;
        }
        if (next == 0 || next != rows.size()) throw stale();
        save(new Batch(batch.id(), batch.version() + 1, batch.startedAt(), null, batch.items(), batch.hints(),
                batch.reviewedIds(), batch.beforeAttemptIds()));
        rows.forEach(row -> row.setSelectedBatchId(batch.id()));
    }

    void end(Reference ref) {
        var batch = requireUnfinished(ref);
        var ended = batch.items().stream().map(item -> item.state().unfinished()
                ? item.change(State.ENDED, Reason.NONE) : item).toList();
        save(new Batch(batch.id(), batch.version() + 1, batch.startedAt(), null, ended, batch.hints(),
                batch.reviewedIds(), batch.beforeAttemptIds()));
    }

    /** 本人核实当前版本的清单后一次写入。绝不解除在途占位、恢复任务或标记成功。 */
    int acknowledgeDeferred(Reference ref, Set<Long> automaticReviewed) {
        var batch = load();
        if (batch == null || !batch.id().equals(ref.batchId()) || batch.version() != ref.version()
                || batch.reservation() != null || !batch.needsReview()) throw stale();
        var protectedIds = new HashSet<>(batch.reviewedIds());
        var before = new HashSet<>(batch.beforeAttemptIds());
        var changed = new ArrayList<Entry>();
        int count = 0;
        for (var item : batch.items()) {
            if (item.state() == State.DEFERRED) {
                // 本次没点过，不能抵消更早定向或按规则找岗时可能已经发出的操作。
                long id = item.candidateId();
                boolean firstReview = protectedIds.add(id);
                if (!item.beforeAttempt() || automaticReviewed.contains(id)) before.remove(id);
                else if (firstReview) before.add(id);
                item = item.change(State.REVIEWED, item.reason());
                count++;
            }
            changed.add(item);
        }
        save(new Batch(batch.id(), batch.version() + 1, batch.startedAt(), null, changed, batch.hints(), protectedIds, before));
        return count;
    }

    void retainReviewed(Batch batch, Set<Long> remaining) {
        if (!batch.reviewedIds().equals(remaining)) {
            if (batch.reservation() != null || !batch.reviewedIds().containsAll(remaining)) throw stale();
            var before = new HashSet<>(batch.beforeAttemptIds());
            before.retainAll(remaining);
            save(new Batch(batch.id(), batch.version() + 1, batch.startedAt(), null,
                    batch.items(), batch.hints(), remaining, before));
        }
    }

    void checkpoint(JobMatchCandidateEntity row, State next, Reason reason) {
        if (row.getSelectedBatchId() == null) return;
        Batch batch = current(row);
        save(batch.change(row.getId(), null, item -> {
            if (!item.matches(row) || (item.state() != State.WAITING && item.state() != State.CHECKING)) throw stale();
            return item.change(next, reason);
        }));
    }

    boolean deferBeforeAttempt(JobMatchCandidateEntity row) {
        if (row == null || row.getId() == null || row.getSelectedBatchId() == null) return false;
        Batch batch = load();
        if (batch == null || !batch.id().equals(row.getSelectedBatchId()) || batch.reservation() != null) return false;
        Entry current = batch.items().stream().filter(item -> item.candidateId() == row.getId()).findFirst().orElse(null);
        if (current == null || !current.matches(row) || !"boss".equals(current.platform())
                || current.state() != State.CHECKING || current.reason() != Reason.NONE) return false;
        save(batch.change(row.getId(), null, item -> {
            if (!item.matches(row) || item.state() != State.CHECKING || item.reason() != Reason.NONE
                    || !"boss".equals(item.platform())) throw stale();
            return new Entry(item.candidateId(), item.platform(), item.revision(), item.family(),
                    State.DEFERRED, Reason.ENTRY_UNVERIFIED, null);
        }));
        return true;
    }

    void reserve(List<JobMatchCandidateEntity> rows, String id, Map<String, String> after) {
        var row = rows.getFirst();
        if (row.getSelectedBatchId() == null) {
            Batch batch = load();
            if (batch != null && (batch.unfinished() || batch.reservation() != null || batch.needsReview()
                    || rows.stream().anyMatch(r -> batch.protects(r.getId()))))
                throw stale();
            return;
        }
        if (rows.size() != 1) throw stale();
        Batch batch = current(row);
        Batch reserved = batch.change(row.getId(), id, item -> {
            if (!item.matches(row) || (item.state() != State.CHECKING && item.state() != State.WAITING)) throw stale();
            return item.change(State.UNCERTAIN, Reason.NONE);
        });
        after.put(KEY, encode(reserved));
    }

    void signal(JobMatchCandidateEntity row, Reason reason) {
        if (row.getSelectedBatchId() == null) return;
        Batch batch = load();
        if (batch == null || !batch.id().equals(row.getSelectedBatchId()) || batch.reservation() == null) throw stale();
        save(batch.change(row.getId(), batch.reservation(), item -> {
            if (!item.matches(row) || !item.state().pending()) throw stale();
            if ("boss".equals(item.platform())) {
                if ((reason == Reason.TEXT || reason == Reason.PLATFORM_TEXT) && item.state() == State.UNCERTAIN
                        || reason == Reason.PLATFORM_IMAGE && item.reason() == Reason.PLATFORM_TEXT
                        || reason == Reason.IMAGE && item.reason() == Reason.TEXT
                        || reason == Reason.ATTACHMENT_DECLINED
                        && (item.reason() == Reason.TEXT || item.reason() == Reason.PLATFORM_TEXT))
                    return item.change(State.TEXT_UNCERTAIN, reason);
            } else if (reason == Reason.APPLICATION && ("51job".equals(item.platform()) || "zhilian".equals(item.platform()))) {
                return item.change(State.UNCERTAIN, reason);
            }
            throw stale();
        }));
    }

    Map<String, String> complete(ResumeMatchService.PendingDelivery pending, State result, Reason reason) {
        Batch batch = load();
        if (batch == null || batch.reservation() == null) {
            if (pending.batchId() != null) throw damaged();
            return Map.of();
        }
        if (!batch.id().equals(pending.batchId())) throw damaged();
        if (!batch.reservation().equals(pending.id()) || pending.candidateIds().size() != 1) throw stale();
        var updated = batch.change(pending.candidateIds().getFirst(), null, item -> {
            if (!item.state().pending() || !item.platform().equals(pending.platform())) throw stale();
            if ((result == State.WAITING || result == State.REJECTED)
                    && (item.state() != State.UNCERTAIN || item.reason() != Reason.NONE)) throw stale();
            if (result == State.REJECTED && !reason.refusal()) throw stale();
            if (result == State.DEFERRED) {
                if (!"boss".equals(item.platform()) || !reason.canDeferAfter(item.reason())) throw stale();
                return new Entry(item.candidateId(), item.platform(), item.revision(), item.family(), result, reason, pending.startedAt());
            }
            if (result == State.INITIATED && (item.reason() == Reason.APPLICATION || item.reason() == Reason.IMAGE
                    || item.reason() == Reason.PLATFORM_IMAGE))
                return item.change(State.CONFIRMED, item.reason());
            if (result == State.INITIATED && item.reason() == Reason.ATTACHMENT_DECLINED)
                return item.change(State.PARTIAL, item.reason());
            return item.change(result, reason == Reason.NONE ? item.reason() : reason);
        });
        return Map.of(KEY, encode(updated));
    }

    boolean settled(List<JobMatchCandidateEntity> rows) {
        Batch batch = load();
        if (batch == null || rows.isEmpty() || batch.reservation() != null) return false;
        return rows.stream().allMatch(row -> batch.id().equals(row.getSelectedBatchId()) && batch.items().stream()
                .anyMatch(entry -> entry.matches(row) && entry.state().settled()));
    }
}
