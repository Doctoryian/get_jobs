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

    @Update("CREATE INDEX IF NOT EXISTS gj_observation_round ON gj_candidate_observation(round_id, kind)")
    void ensureRoundIndex();

    @Update("CREATE INDEX IF NOT EXISTS gj_candidate_similar ON gj_job_match_candidate(platform,company_name,job_name,location)")
    void ensureSimilarIndex();

    @Insert("INSERT INTO gj_candidate_round(started_at) VALUES(#{startedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insertRound(Map<String, Object> round);

    // 最近 20 轮以外只留每个岗位最后一次观察（包括最后明确在招时间）。
    @Update("""
            DELETE FROM gj_candidate_observation AS old WHERE round_id <= #{cutoff} AND EXISTS (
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
