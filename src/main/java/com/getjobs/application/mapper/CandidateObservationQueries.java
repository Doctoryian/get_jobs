package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.entity.JobMatchCandidateEntity.RadarFact;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/** 复用候选池连接。只在薪资或 JD 实际改变时记旧值，不复制整份候选材料。 */
public interface CandidateObservationQueries {
    static void filterRound(LambdaQueryWrapper<JobMatchCandidateEntity> query, long round, String radar) {
        String sql = "id IN (SELECT candidate_id FROM gj_candidate_observation WHERE round_id={0}";
        switch (radar) {
            case "ROUND", "ALL" -> query.apply(sql + " AND kind<>'ACTION_ONLY')", round);
            case "REPOST" -> query.apply(sql + " AND kind<>'ACTION_ONLY' AND repost_of IS NOT NULL)", round);
            case "CHANGED" -> query.apply(sql + " AND kind IN ('CHANGED','REOPENED'))", round);
            case "ACTION" -> query.apply(sql + " AND action_pending=1)", round);
            default -> query.apply(sql + " AND kind={1})", round, radar);
        }
    }

    static void orderByObservation(QueryWrapper<JobMatchCandidateEntity> query, Long round) {
        // 排序表达式不使用请求原文，仅接受已校验的数字轮次。
        String selected = round == null ? "" : " AND round_id=" + round;
        query.orderByDesc("(SELECT max(observed_at) FROM gj_candidate_observation WHERE candidate_id=gj_job_match_candidate.id"
                + selected + ")", "id");
    }

    @Update("CREATE TABLE IF NOT EXISTS gj_candidate_round (id INTEGER PRIMARY KEY AUTOINCREMENT, started_at TEXT NOT NULL)")
    void ensureRounds();

    @Update("""
            CREATE TABLE IF NOT EXISTS gj_candidate_observation (
                candidate_id INTEGER NOT NULL, round_id INTEGER NOT NULL, kind TEXT NOT NULL,
                observed_at TEXT, last_open_at TEXT, previous_salary TEXT, previous_jd TEXT, recorded_salary TEXT, recorded_jd TEXT,
                repost_of INTEGER, action_pending INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(candidate_id, round_id)
            )
            """)
    void ensureObservations();

    // 只保存用户的布尔核实结果和单程分钟；无家庭地址、路线或模型输出。
    @Update("""
            CREATE TABLE IF NOT EXISTS gj_candidate_care (
                candidate_id INTEGER PRIMARY KEY, revision INTEGER NOT NULL, archived INTEGER NOT NULL,
                commute_minutes INTEGER, yes_keys TEXT NOT NULL, no_keys TEXT NOT NULL
            )
            """)
    void ensureCare();

    // 一次明确的「不投此岗」才写入。旧库可能有多条指向同一编号的候选，恢复时保留各自原有的归档选择。
    @Update("""
            CREATE TABLE IF NOT EXISTS gj_candidate_exclusion (
                candidate_id INTEGER PRIMARY KEY, platform TEXT NOT NULL, posting_key TEXT NOT NULL,
                was_archived INTEGER NOT NULL, UNIQUE(platform,posting_key,candidate_id)
            )
            """)
    void ensureExclusions();

    @Select("SELECT EXISTS(SELECT 1 FROM gj_candidate_exclusion WHERE platform=#{platform} AND posting_key=#{key})")
    boolean excludes(@Param("platform") String platform, @Param("key") String key);

    @Select("SELECT DISTINCT substr(posting_key,4) FROM gj_candidate_exclusion WHERE platform=#{platform}")
    List<String> excludedPostingIds(String platform);

    @Insert("INSERT INTO gj_candidate_exclusion(candidate_id,platform,posting_key,was_archived) VALUES(#{id},#{platform},#{key},#{archived})")
    int exclude(@Param("id") long id, @Param("platform") String platform, @Param("key") String key,
                @Param("archived") boolean archived);

    @Update("DELETE FROM gj_candidate_exclusion WHERE candidate_id=#{id}")
    int restore(long id);

    @Select("SELECT EXISTS(SELECT 1 FROM gj_candidate_observation WHERE candidate_id=#{id} AND action_pending=1)")
    boolean hasAction(long id);

    record CareData(long id, int revision, boolean archived, Integer commuteMinutes, String yesKeys,
                    String noKeys, boolean stale, Boolean archivedBeforeExclusion) {
        public boolean excluded() { return archivedBeforeExclusion != null; }
    }

    // 不用 updated_at 判定时效：改文案、改配置都不是新观察。没有观察时间的旧数据不推断过期。
    String STALE = " (delivered=0 AND coalesce(julianday('now','localtime','-30 days') > "
            + "(SELECT julianday(max(observed_at)) FROM gj_candidate_observation WHERE candidate_id=gj_job_match_candidate.id),0))";
    String EXCLUDED = "id IN (SELECT candidate_id FROM gj_candidate_exclusion)";
    String ARCHIVED = "(id IN (SELECT candidate_id FROM gj_candidate_care WHERE archived=1) OR " + EXCLUDED + ")";
    String HELD = "(" + ARCHIVED + " OR " + STALE + ")";
    String IDS = "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>";

    @Select("<script>SELECT id, coalesce(c.revision,0), coalesce(c.archived,0), c.commute_minutes, "
            + "coalesce(c.yes_keys,''), coalesce(c.no_keys,'')," + STALE
            + ", e.was_archived FROM gj_job_match_candidate LEFT JOIN gj_candidate_care c ON c.candidate_id=id "
            + "LEFT JOIN gj_candidate_exclusion e ON e.candidate_id=id WHERE id IN " + IDS + "</script>")
    List<CareData> candidateCare(@Param("ids") List<Long> ids);

    @Select("SELECT EXISTS(SELECT 1 FROM gj_candidate_care WHERE candidate_id=#{id} AND archived=1)")
    boolean archived(long id);

    @Select("<script>SELECT count(*) FROM gj_job_match_candidate WHERE id IN " + IDS + " AND " + HELD + "</script>")
    int countHeld(@Param("ids") List<Long> ids);

    @Insert("""
            INSERT INTO gj_candidate_care(candidate_id,revision,archived,commute_minutes,yes_keys,no_keys)
            VALUES(#{id},1,#{archived},#{commuteMinutes},#{yesKeys},#{noKeys})
            ON CONFLICT(candidate_id) DO NOTHING
            """)
    int createCare(CareData care);

    @Update("""
            UPDATE gj_candidate_care SET revision=revision+1, archived=#{archived}, commute_minutes=#{commuteMinutes},
                yes_keys=#{yesKeys}, no_keys=#{noKeys} WHERE candidate_id=#{id} AND revision=#{revision}
            """)
    int updateCare(CareData care);

    @Update("DELETE FROM gj_candidate_care WHERE candidate_id NOT IN (SELECT id FROM gj_job_match_candidate)")
    void removeClearedCare();

    @Update("CREATE INDEX IF NOT EXISTS gj_observation_round ON gj_candidate_observation(round_id, kind)")
    void ensureRoundIndex();

    @Update("CREATE INDEX IF NOT EXISTS gj_candidate_similar ON gj_job_match_candidate(platform,company_name,job_name,location)")
    void ensureSimilarIndex();

    @Insert("INSERT INTO gj_candidate_round(started_at) VALUES(#{startedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insertRound(Map<String, Object> round);

    // 最近 20 轮以外保留末次观察和待核实操作；新观察不能覆盖旧操作的防重依据。
    @Update("""
            DELETE FROM gj_candidate_observation AS old WHERE round_id <= #{cutoff} AND old.action_pending=0 AND EXISTS (
                SELECT 1 FROM gj_candidate_observation AS newer
                WHERE newer.candidate_id = old.candidate_id AND newer.round_id > old.round_id)
            """)
    void pruneObservations(long cutoff);

    @Update("DELETE FROM gj_candidate_round WHERE id <= #{cutoff}")
    void pruneRounds(long cutoff);

    @Update("DELETE FROM gj_candidate_observation WHERE candidate_id NOT IN (SELECT id FROM gj_job_match_candidate)")
    void removeClearedObservations();

    @Select("SELECT id, started_at AS startedAt FROM gj_candidate_round ORDER BY id DESC LIMIT 20")
    List<Map<String, Object>> recentRounds();

    @Select("""
            SELECT count(CASE WHEN kind<>'ACTION_ONLY' THEN 1 END) AS observed, count(CASE WHEN kind='NEW' THEN 1 END) AS newCount,
                   count(CASE WHEN kind IN ('CHANGED','REOPENED') THEN 1 END) AS changed,
                   count(CASE WHEN kind='REPEAT' THEN 1 END) AS repeated,
                   count(CASE WHEN kind='CLOSED' THEN 1 END) AS closed,
                   count(CASE WHEN kind='UNKNOWN' THEN 1 END) AS uncertain,
                   count(CASE WHEN action_pending=1 THEN 1 END) AS actions,
                   count(CASE WHEN kind<>'ACTION_ONLY' THEN repost_of END) AS reposts
            FROM gj_candidate_observation WHERE round_id=#{round}
            """)
    Map<String, Object> roundCounts(long round);

    String FACT_FIELDS = "candidate_id,round_id,kind,observed_at,last_open_at,previous_salary,previous_jd,recorded_salary,recorded_jd,repost_of,action_pending";

    @Select("SELECT " + FACT_FIELDS + " FROM gj_candidate_observation WHERE candidate_id=#{id} ORDER BY round_id DESC LIMIT 1")
    RadarFact lastObservation(long id);

    @Select("<script>SELECT " + FACT_FIELDS + " FROM gj_candidate_observation o WHERE candidate_id IN " + """
            <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            <choose>
              <when test="round != null">AND round_id=#{round}</when>
              <otherwise>AND round_id=(SELECT max(round_id) FROM gj_candidate_observation WHERE candidate_id=o.candidate_id)</otherwise>
            </choose>
            </script>
            """)
    List<RadarFact> observations(@Param("ids") List<Long> ids, @Param("round") Long round);

    @Insert("""
            INSERT INTO gj_candidate_observation(candidate_id,round_id,kind,observed_at,last_open_at,previous_salary,previous_jd,recorded_salary,recorded_jd,repost_of,action_pending)
            VALUES(#{candidateId},#{roundId},#{kind},#{observedAt},#{lastOpenAt},#{previousSalary},#{previousJd},#{recordedSalary},#{recordedJd},#{repostOf},#{actionPending})
            ON CONFLICT(candidate_id,round_id) DO UPDATE SET kind=excluded.kind, observed_at=excluded.observed_at,
            last_open_at=excluded.last_open_at, previous_salary=excluded.previous_salary, previous_jd=excluded.previous_jd,
            recorded_salary=excluded.recorded_salary, recorded_jd=excluded.recorded_jd,
            repost_of=excluded.repost_of, action_pending=max(action_pending,excluded.action_pending)
            """)
    void saveObservation(RadarFact fact);

    @Select("""
            SELECT id FROM gj_job_match_candidate WHERE platform=#{platform} AND company_name=#{companyName}
            AND job_name=#{jobName} AND location=#{location} AND posting_key LIKE 'id:%' AND posting_key<>#{postingKey}
            AND created_at IS NOT NULL AND substr(created_at,1,10) < substr(#{createdAt},1,10)
            ORDER BY created_at DESC, id DESC LIMIT 1
            """)
    Long earlierPosting(JobMatchCandidateEntity row);
}
