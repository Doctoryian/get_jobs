package com.getjobspreview;

import com.getjobs.application.resume.ResumeImportStore;
import com.getjobs.application.resume.ResumeImportStore.VersionReference;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class LocalPreviewRuns {
    private static final Logger LOG = LoggerFactory.getLogger(LocalPreviewRuns.class);
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern JOB_ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Set<String> SOURCES = Set.of("manual", "boss", "liepin", "51job", "zhilian");
    private static final Set<String> STAGES = Set.of("inbox", "saved", "applied", "interview", "offer", "closed");
    private final JdbcTemplate jdbc;
    private final DataSource source;
    private final TransactionTemplate transaction;
    private final ResumeImportStore resumes;
    private final Clock clock;
    private final java.util.concurrent.ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("getjobs-preview").daemon().factory());
    private volatile boolean unavailable;

    LocalPreviewRuns(JdbcTemplate jdbc, DataSource source, TransactionTemplate transaction,
                     ResumeImportStore resumes, Clock clock) {
        this.jdbc = jdbc;
        this.source = source;
        this.transaction = transaction;
        this.resumes = resumes;
        this.clock = clock;
    }

    @PostConstruct
    void initialize() {
        new ResourceDatabasePopulator(new ClassPathResource("schema/run-preview.sql")).execute(source);
        transaction.executeWithoutResult(ignored -> closeInterrupted("INTERRUPTED", "NEEDS_REVIEW", "上一次运行中断，未自动补跑。"));
        worker.scheduleWithFixedDelay(this::tick, 650, 650, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stopWorker() {
        worker.shutdown();
        try {
            if (!worker.awaitTermination(4, TimeUnit.SECONDS)) worker.shutdownNow();
        } catch (InterruptedException e) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    Overview overview() {
        return transaction.execute(ignored -> new Overview("SIMULATION", LocalDate.now(clock).toString(), clock.getZone().getId(),
                resumes.recentConfirmedVersions(), jdbc.query("""
                SELECT * FROM gj_preview_run ORDER BY created_at DESC, id DESC LIMIT 16
                """, (rs, row) -> summary(rs)), cycle()));
    }

    RunView prepare(PlanInput plan) {
        if (plan == null || plan.jobs() == null || plan.jobs().isEmpty() || plan.jobs().size() > 12) {
            throw problem(HttpStatus.BAD_REQUEST, "请选择 1–12 个岗位。");
        }
        String sourceId = checkedUuid(plan.sourceId());
        String versionId = checkedUuid(plan.versionId());
        var jobs = new ArrayList<JobInput>();
        var ids = new HashSet<String>();
        for (JobInput job : plan.jobs()) {
            if (job == null || job.id() == null || !JOB_ID.matcher(job.id()).matches() || !ids.add(job.id())
                    || job.source() == null || !SOURCES.contains(job.source())
                    || job.stage() == null || !STAGES.contains(job.stage())) {
                throw problem(HttpStatus.BAD_REQUEST, "岗位来源、进度或标识无效，不能重复添加同一岗位。");
            }
            jobs.add(new JobInput(job.id(), text(job.title()), text(job.company()),
                    job.source(), job.stage(), job.sourceApplied()));
        }
        var version = resumes.confirmedVersion(sourceId, versionId).orElseThrow(() ->
                problem(HttpStatus.UNPROCESSABLE_ENTITY, "找不到这份已确认简历。请回到简历材料核对版本。"));
        return transaction.execute(ignored -> {
            String id = UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO gj_preview_run (id, state, version_id, version_label, created_at)
                    VALUES (?, 'PREPARED', ?, ?, ?)
                    """, id, version.versionId(), version.label(), clock.millis());
            int step = 0;
            for (JobInput job : jobs) {
                String state = job.sourceApplied() || !Set.of("saved", "inbox").contains(job.stage()) ? "SKIPPED"
                        : "inbox".equals(job.stage()) ? "NEEDS_REVIEW" : "QUEUED";
                String reason = switch (state) {
                    case "SKIPPED" -> "已有投递记录或已进入跟进阶段，不重复处理。";
                    case "NEEDS_REVIEW" -> "请先在岗位雷达核对信息并收藏。";
                    default -> "等待本机模拟，不会向平台发送。";
                };
                for (Kind kind : Kind.values()) {
                    jdbc.update("""
                            INSERT INTO gj_preview_action (run_id, ordinal, job_id, title, company, source, kind, state, reason)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """, id, ++step, job.id(), job.title(), job.company(), job.source(), kind.name(), state, reason);
                }
            }
            return read(id);
        });
    }

    RunView detail(String id) {
        String checked = checkedUuid(id);
        return transaction.execute(ignored -> read(checked));
    }

    RunView start(String id) {
        String checked = checkedUuid(id);
        if (unavailable) throw problem(HttpStatus.SERVICE_UNAVAILABLE, "本机试跑已暂停，请检查数据库后重启试跑服务。");
        return transaction.execute(ignored -> {
            long now = clock.millis();
            int started = jdbc.update("""
                    UPDATE gj_preview_run SET state='RUNNING', started_at=?
                    WHERE id=? AND state='PREPARED'
                        AND EXISTS (SELECT 1 FROM gj_preview_action WHERE run_id=? AND state='QUEUED')
                        AND NOT EXISTS (SELECT 1 FROM gj_preview_run WHERE state='RUNNING')
                        AND NOT EXISTS (SELECT 1 FROM gj_preview_offer WHERE resumed_at IS NULL)
                    """, now, checked, checked);
            if (started != 0) {
                jdbc.update("UPDATE gj_preview_action SET event_at=? WHERE run_id=? AND state!='QUEUED'", now, checked);
            }
            RunView view = read(checked);
            if ("PREPARED".equals(view.run().state())) {
                if (cycle().paused()) throw problem(HttpStatus.CONFLICT, "本机试跑已暂停。请先明确恢复求职。");
                if (view.actions().stream().noneMatch(action -> "QUEUED".equals(action.state()))) {
                    throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "没有可试跑的岗位。先核对并收藏后重新预览。");
                }
                throw problem(HttpStatus.CONFLICT, "已有一批正在试跑，结束或停止后再开始。");
            }
            return view; // Repeated start for the same run returns its existing state and does not replay actions.
        });
    }

    RunView cancel(String id) {
        String checked = checkedUuid(id);
        return transaction.execute(ignored -> {
            cancelRunning(checked, clock.millis(), "用户已停止，此动作未试跑。");
            return read(checked);
        });
    }

    private void cancelRunning(String id, long now, String reason) {
        if (jdbc.update("UPDATE gj_preview_run SET state='CANCELLED', finished_at=? WHERE id=? AND state='RUNNING'",
                now, id) != 0) {
            jdbc.update("""
                    UPDATE gj_preview_action SET state='CANCELLED', reason=?, event_at=?
                    WHERE run_id=? AND state='QUEUED'
                    """, reason, now, id);
        }
    }

    CycleChange acceptOffer(OfferInput input) {
        if (input == null || !input.confirmed() || input.jobId() == null || !JOB_ID.matcher(input.jobId()).matches()) {
            throw problem(HttpStatus.BAD_REQUEST, "请选择一个 Offer，并明确确认已接受。");
        }
        String decision = checkedUuid(input.id());
        String title = text(input.title());
        String company = text(input.company());
        // The first write arbitrates concurrent start/accept calls before inspecting the run ledger.
        return transaction.execute(ignored -> {
            long now = clock.millis();
            int added = jdbc.update("""
                    INSERT INTO gj_preview_offer (id, job_id, title, company, accepted_at)
                    SELECT ?, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM gj_preview_offer WHERE resumed_at IS NULL)
                    ON CONFLICT(id) DO NOTHING
                    """, decision, input.jobId(), title, company, now);
            if (added == 0) {
                var prior = jdbc.query("SELECT * FROM gj_preview_offer WHERE id=?", (rs, row) -> readOffer(rs), decision)
                        .stream().findFirst();
                if (prior.filter(offer -> offer.jobId().equals(input.jobId()) && offer.title().equals(title)
                        && offer.company().equals(company)).isEmpty()) {
                    throw problem(HttpStatus.CONFLICT, "求职状态已变化，请刷新后重新确认。");
                }
                return new CycleChange("SIMULATION", cycle(), null);
            }
            var running = jdbc.query("SELECT id FROM gj_preview_run WHERE state='RUNNING'", (rs, row) -> rs.getString("id"))
                    .stream().findFirst();
            RunView stopped = null;
            if (running.isPresent()) {
                cancelRunning(running.get(), now, "已确认接受 Offer，此动作未试跑。");
                stopped = read(running.get());
            }
            return new CycleChange("SIMULATION", cycle(), stopped);
        });
    }

    CycleChange resumeSearch(ResumeInput input) {
        if (input == null || !input.confirmed()) throw problem(HttpStatus.BAD_REQUEST, "请明确确认恢复本机求职。");
        String decision = checkedUuid(input.id());
        return transaction.execute(ignored -> {
            int changed = jdbc.update("UPDATE gj_preview_offer SET resumed_at=? WHERE id=? AND resumed_at IS NULL",
                    clock.millis(), decision);
            var current = cycle();
            if (changed == 0 && (current.paused() || current.offer() == null || !decision.equals(current.offer().id()))) {
                throw problem(HttpStatus.CONFLICT, "求职状态已变化，请刷新后重新确认。");
            }
            return new CycleChange("SIMULATION", current, null);
        });
    }

    private SearchCycle cycle() {
        var latest = jdbc.query("SELECT * FROM gj_preview_offer ORDER BY rowid DESC LIMIT 1", (rs, row) -> readOffer(rs))
                .stream().findFirst().orElse(null);
        return new SearchCycle(latest != null && latest.resumedAt() == null, latest);
    }

    private static OfferDecision readOffer(ResultSet rs) throws SQLException {
        return new OfferDecision(rs.getString("id"), rs.getString("job_id"), rs.getString("title"),
                rs.getString("company"), rs.getLong("accepted_at"), nullableLong(rs, "resumed_at"));
    }

    Report report(String day) {
        LocalDate date;
        try {
            if (day == null || !day.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException();
            date = LocalDate.parse(day);
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw problem(HttpStatus.BAD_REQUEST, "请选择有效的日报日期。");
        }
        long from = date.atStartOfDay(clock.getZone()).toInstant().toEpochMilli();
        long until = date.plusDays(1).atStartOfDay(clock.getZone()).toInstant().toEpochMilli();
        Map<Kind, Map<String, Long>> totals = new EnumMap<>(Kind.class);
        for (Kind kind : Kind.values()) totals.put(kind, new java.util.LinkedHashMap<>());
        jdbc.query("""
                SELECT kind, state, COUNT(*) AS total FROM gj_preview_action
                WHERE event_at >= ? AND event_at < ? GROUP BY kind, state
                """, rs -> {
            totals.get(Kind.valueOf(rs.getString("kind"))).put(rs.getString("state"), rs.getLong("total"));
        }, from, until);
        return new Report("SIMULATION", date.toString(), clock.getZone().getId(), totals);
    }

    private void tick() {
        if (unavailable) return;
        try {
            if (!Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM gj_preview_run WHERE state='RUNNING')", Boolean.class))) return;
            transaction.executeWithoutResult(ignored -> {
                long now = clock.millis();
                jdbc.update("""
                        UPDATE gj_preview_action SET state='SIMULATED', reason=?, event_at=?
                        WHERE (run_id, ordinal) = (
                            SELECT a.run_id, a.ordinal FROM gj_preview_action a JOIN gj_preview_run r ON r.id=a.run_id
                            WHERE r.state='RUNNING' AND a.state='QUEUED' ORDER BY a.ordinal LIMIT 1
                        )
                        """, "本机模拟完成；没有向平台发送。", now);
                jdbc.update("""
                        UPDATE gj_preview_run SET state='COMPLETED', finished_at=?
                        WHERE state='RUNNING' AND NOT EXISTS (
                            SELECT 1 FROM gj_preview_action WHERE run_id=gj_preview_run.id AND state='QUEUED'
                        )
                        """, now);
            });
        } catch (DataAccessException e) {
            unavailable = true;
            LOG.error("本机试跑已暂停，数据库异常 ({})", e.getClass().getSimpleName());
            try {
                transaction.executeWithoutResult(ignored -> closeInterrupted("FAILED", "FAILED", "本机数据库异常，动作未完成。"));
            } catch (DataAccessException recoveryFailure) {
                LOG.error("试跑结果无法写回；下次启动将核对未完成记录 ({})", recoveryFailure.getClass().getSimpleName());
            }
        }
    }

    private void closeInterrupted(String runState, String actionState, String reason) {
        long now = clock.millis();
        jdbc.update("""
                UPDATE gj_preview_action SET state=?, reason=?, event_at=?
                WHERE run_id IN (SELECT id FROM gj_preview_run WHERE state='RUNNING') AND state='QUEUED'
                """, actionState, reason, now);
        jdbc.update("UPDATE gj_preview_run SET state=?, finished_at=? WHERE state='RUNNING'", runState, now);
    }

    private RunView read(String id) {
        RunSummary summary = jdbc.query("SELECT * FROM gj_preview_run WHERE id=?", (rs, row) -> summary(rs), id)
                .stream().findFirst().orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "找不到这批试跑。"));
        var actions = jdbc.query("SELECT * FROM gj_preview_action WHERE run_id=? ORDER BY ordinal", (rs, row) ->
                new Action(rs.getInt("ordinal"), rs.getString("job_id"), rs.getString("title"), rs.getString("company"),
                        rs.getString("source"), Kind.valueOf(rs.getString("kind")), rs.getString("state"),
                        rs.getString("reason"), nullableLong(rs, "event_at")), id);
        return new RunView("SIMULATION", summary, actions);
    }

    private static RunSummary summary(ResultSet rs) throws SQLException {
        return new RunSummary(rs.getString("id"), rs.getString("state"), rs.getString("version_label"),
                rs.getLong("created_at"), nullableLong(rs, "started_at"), nullableLong(rs, "finished_at"));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static String checkedUuid(String id) {
        if (id == null || !UUID_TEXT.matcher(id).matches()) throw problem(HttpStatus.BAD_REQUEST, "版本或试跑标识无效。");
        return id;
    }

    private static String text(String value) {
        if (value == null || value.length() > 120 || value.isBlank() || value.chars().anyMatch(Character::isISOControl)) {
            throw problem(HttpStatus.BAD_REQUEST, "岗位名称和公司须为 1–120 个字符，不含控制字符。");
        }
        return value.strip();
    }

    private static ResponseStatusException problem(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }

    enum Kind { GREETING, APPLICATION }
    record JobInput(String id, String title, String company, String source, String stage, boolean sourceApplied) {}
    record PlanInput(String sourceId, String versionId, List<JobInput> jobs) {}
    record Overview(String mode, String day, String timeZone, List<VersionReference> versions, List<RunSummary> runs,
                    SearchCycle cycle) {}
    record OfferInput(String id, String jobId, String title, String company, boolean confirmed) {}
    record ResumeInput(String id, boolean confirmed) {}
    record OfferDecision(String id, String jobId, String title, String company, long acceptedAt, Long resumedAt) {}
    record SearchCycle(boolean paused, OfferDecision offer) {}
    record CycleChange(String mode, SearchCycle cycle, RunView stoppedRun) {}
    record RunSummary(String id, String state, String versionLabel, long createdAt, Long startedAt, Long finishedAt) {}
    record RunView(String mode, RunSummary run, List<Action> actions) {}
    record Action(int ordinal, String jobId, String title, String company, String source, Kind kind,
                  String state, String reason, Long eventAt) {}
    record Report(String mode, String day, String timeZone, Map<Kind, Map<String, Long>> totals) {}
}
