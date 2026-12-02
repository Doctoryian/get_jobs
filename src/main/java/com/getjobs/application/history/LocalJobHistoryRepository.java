package com.getjobs.application.history;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * 本机岗位历史只读仓储层：集中封装受控白名单表的只读分页 SQL，杜绝 Controller 直接拼写或执行 SQL。
 */
@Repository
public class LocalJobHistoryRepository {

    public record HistoryPage(boolean available, List<HistoryRow> items, long total) {}

    public record HistoryRow(
            String id,
            String title,
            String company,
            String location,
            String salary,
            String experience,
            String degree,
            String url,
            String description,
            boolean sourceApplied
    ) {}

    private record SourceSpec(String table, String orderColumn, String projection) {}

    private static final String JOB_TITLE_LAYOUT = """
            substr(CAST(job_id AS TEXT), 1, 81) AS id,
            substr(job_title, 1, 120) AS title, substr(comp_name, 1, 120) AS company,
            substr(job_area, 1, 100) AS location, substr(job_salary_text, 1, 100) AS salary,
            substr(job_exp_req, 1, 100) AS experience, substr(job_edu_req, 1, 100) AS degree,
            CASE WHEN length(job_link) <= 1600 THEN job_link END AS url, NULL AS description,
            CASE WHEN delivered = 1 THEN 1 ELSE 0 END AS source_applied
            """;

    private static final Map<String, SourceSpec> SOURCES = Map.of(
            "boss", new SourceSpec("boss_data", "id", """
                    substr(CAST(id AS TEXT), 1, 81) AS id,
                    substr(job_name, 1, 120) AS title, substr(company_name, 1, 120) AS company,
                    substr(location, 1, 100) AS location, substr(salary, 1, 100) AS salary,
                    substr(experience, 1, 100) AS experience, substr(degree, 1, 100) AS degree,
                    CASE WHEN length(job_url) <= 1600 THEN job_url END AS url,
                    substr(job_description, 1, 4001) AS description,
                    CASE WHEN delivery_status = '已投递' THEN 1 ELSE 0 END AS source_applied
                    """),
            "liepin", new SourceSpec("liepin_data", "job_id", JOB_TITLE_LAYOUT),
            "51job", new SourceSpec("job51_data", "job_id", JOB_TITLE_LAYOUT),
            "zhilian", new SourceSpec("zhilian_data", "id", """
                    substr(job_id, 1, 81) AS id,
                    substr(job_title, 1, 120) AS title, substr(company_name, 1, 120) AS company,
                    substr(location, 1, 100) AS location, substr(salary, 1, 100) AS salary,
                    substr(experience, 1, 100) AS experience, substr(degree, 1, 100) AS degree,
                    CASE WHEN length(job_link) <= 1600 THEN job_link END AS url, NULL AS description,
                    CASE WHEN delivery_status = '已投递' THEN 1 ELSE 0 END AS source_applied
                    """)
    );

    private final JdbcTemplate jdbc;

    public LocalJobHistoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean supportsSource(String key) {
        return key != null && SOURCES.containsKey(key);
    }

    public HistoryPage listPage(String key, int page, int size) {
        SourceSpec source = SOURCES.get(key);
        if (source == null) {
            throw new IllegalArgumentException("未知的岗位来源。");
        }
        boolean available = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='table' AND name=?)",
                Boolean.class,
                source.table()
        ));
        if (!available) {
            return new HistoryPage(false, List.of(), 0);
        }
        // 表名、排序列和投影字段均来自静态不可变白名单，分页参数全部通过 ? 绑定
        Long totalObj = jdbc.queryForObject("SELECT COUNT(*) FROM " + source.table(), Long.class);
        long total = totalObj == null ? 0L : totalObj;
        List<HistoryRow> items = jdbc.query(
                "SELECT " + source.projection() + " FROM " + source.table()
                        + " ORDER BY " + source.orderColumn() + " DESC LIMIT ? OFFSET ?",
                (row, index) -> new HistoryRow(
                        row.getString("id"),
                        row.getString("title"),
                        row.getString("company"),
                        row.getString("location"),
                        row.getString("salary"),
                        row.getString("experience"),
                        row.getString("degree"),
                        row.getString("url"),
                        row.getString("description"),
                        row.getBoolean("source_applied")
                ),
                size,
                (long) (page - 1) * size
        );
        return new HistoryPage(true, items, total);
    }
}
