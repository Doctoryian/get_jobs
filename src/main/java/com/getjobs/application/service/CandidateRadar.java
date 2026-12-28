package com.getjobs.application.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.entity.JobMatchCandidateEntity.RadarFact;
import com.getjobs.application.mapper.JobMatchCandidateMapper;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

/** 一次队列（或单平台任务）对应一轮。仅采集已有观察，不另发平台请求。 */
@Slf4j
public final class CandidateRadar {
    private record Round(long id, Set<String> openIds, AtomicBoolean actionError) {
        Round(long id) { this(id, new HashSet<>(), new AtomicBoolean()); }
    }
    private static final ThreadLocal<Round> CURRENT = new ThreadLocal<>();

    private CandidateRadar() {}

    public static void run(ResumeMatchService pool, Runnable task) {
        var previous = CURRENT.get();
        try {
            CURRENT.set(new Round(pool.beginRound()));
            task.run();
        } finally {
            restore(previous);
        }
    }

    /** Playwright 在线程池中串行执行；必须显式带入轮次并在任务结束时还原。 */
    public static Callable<Integer> capture(ResumeMatchService pool, java.util.function.BooleanSupplier stopped,
                                            Callable<Integer> task) {
        Round parent = CURRENT.get();
        return () -> {
            if (stopped.getAsBoolean()) return 0;
            var previous = CURRENT.get();
            try {
                CURRENT.set(parent == null ? new Round(pool.beginRound()) : parent);
                return stopped.getAsBoolean() ? 0 : task.call();
            } finally {
                restore(previous);
            }
        };
    }

    private static void restore(Round previous) {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }

    public static Long currentId() {
        return CURRENT.get() == null ? null : CURRENT.get().id();
    }

    static long begin(JobMatchCandidateMapper mapper) {
        Map<String, Object> round = new HashMap<>();
        round.put("startedAt", LocalDateTime.now().toString());
        mapper.insertRound(round);
        long id = ((Number) Objects.requireNonNull(round.get("id"), "观察轮次未能保存")).longValue();
        if (id > 20) {
            mapper.pruneObservations(id - 20);
            mapper.pruneRounds(id - 20);
        }
        return id;
    }

    static void observeBoss(JobMatchCandidateMapper mapper, String id, String kind, boolean open) {
        if (id == null || id.isBlank()) return;
        String key = "id:" + id;
        if (CURRENT.get() != null) {
            if (open) CURRENT.get().openIds.add(key);
            else CURRENT.get().openIds.remove(key);
        }
        var target = new JobMatchCandidateEntity();
        target.setPlatform("boss");
        target.setPostingKey(key);
        var row = ResumeMatchService.findPosting(mapper, target);
        if (row != null) write(mapper, row, kind, null, null, open, false);
    }

    static void record(JobMatchCandidateMapper mapper, JobMatchCandidateEntity row, boolean fresh,
                       String salary, String jd) {
        String oldSalary = changedFrom(salary, row.getSalary());
        String oldJd = changedFrom(jd, row.getJdSummary());
        boolean open = CURRENT.get() != null && "boss".equals(row.getPlatform())
                && CURRENT.get().openIds.contains(row.getPostingKey());
        String kind = fresh ? "NEW" : oldSalary != null || oldJd != null ? "CHANGED" : "REPEAT";
        write(mapper, row, kind, oldSalary, oldJd, open, false);
    }

    static void action(JobMatchCandidateMapper mapper, JobMatchCandidateEntity row) {
        // 此时平台动作和首条材料快照已经发生。附表故障不能让调用方以为可以再次发送。
        try {
            write(mapper, row, "REPEAT", null, null, false, true);
        } catch (RuntimeException failure) {
            if (CURRENT.get() != null) CURRENT.get().actionError().set(true);
            log.warn("平台操作已记录，轮次统计未完成，请从待核实清单查看：{}", failure.getClass().getSimpleName());
        }
    }

    static boolean actionCountIncomplete() {
        return CURRENT.get() != null && CURRENT.get().actionError().get();
    }

    private static String changedFrom(String before, String after) {
        return before == null || before.isBlank() || after == null || after.isBlank()
                || before.strip().equals(after.strip()) ? null : before;
    }

    private static void write(JobMatchCandidateMapper mapper, JobMatchCandidateEntity row, String kind,
                              String salary, String jd, boolean open, boolean action) {
        if (row.getId() == null) return;
        long round = CURRENT.get() == null ? begin(mapper) : CURRENT.get().id();
        var last = mapper.lastObservation(row.getId());
        boolean same = last != null && last.roundId() == round;
        if (same && action) {
            // 点击本身不是一次新观察，不能用排队时的旧材料冲掉本轮已核实的变化。
            mapper.saveObservation(new RadarFact(row.getId(), round, last.kind(), last.observedAt(), last.lastOpenAt(),
                    last.previousSalary(), last.previousJd(), last.recordedSalary(), last.recordedJd(), last.repostOf(), true));
            return;
        }
        String now = action ? last == null ? null : last.observedAt() : LocalDateTime.now().toString();
        if (action) kind = "ACTION_ONLY";
        String lastOpen = open ? now : last == null ? null : last.lastOpenAt();
        Long repost = last == null ? null : last.repostOf();
        if ("NEW".equals(kind) && row.getPostingKey() != null && row.getPostingKey().startsWith("id:")
                && row.getLocation() != null && !row.getLocation().isBlank()) {
            repost = mapper.earlierPosting(row);
        }
        if (same) {
            // 一岗一行。重见/点击不抹去本轮首见、变化、闭岗或当时的材料。
            // 同一轮多次看到不同值时，对照轮初和最终值；中途变化又恢复不算净变化。
            if (last.previousSalary() != null) salary = changedFrom(last.previousSalary(), row.getSalary());
            if (last.previousJd() != null) jd = changedFrom(last.previousJd(), row.getJdSummary());
            if ("REPEAT".equals(kind) && !"ACTION_ONLY".equals(last.kind()) && !(open && "UNKNOWN".equals(last.kind()))
                    || "CHANGED".equals(kind) && Set.of("NEW", "REOPENED", "CLOSED").contains(last.kind())) {
                kind = last.kind();
            }
            action |= last.actionPending();
            if ("CHANGED".equals(kind) && salary == null && jd == null) kind = "REPEAT";
        }
        mapper.saveObservation(new RadarFact(row.getId(), round, kind, now, lastOpen, salary, jd,
                salary == null ? null : row.getSalary(), jd == null ? null : row.getJdSummary(), repost, action));
    }

    static void attach(JobMatchCandidateMapper mapper, List<JobMatchCandidateEntity> rows, Long round) {
        if (rows.isEmpty()) return;
        Map<Long, JobMatchCandidateEntity> byId = new HashMap<>();
        for (var row : rows) byId.put(row.getId(), row);
        for (var fact : mapper.observations(List.copyOf(byId.keySet()), round)) {
            byId.get(fact.candidateId()).setRadar(fact);
        }
    }
}
