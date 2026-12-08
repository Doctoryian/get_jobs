package com.getjobs.application.resume;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.getjobs.application.resume.ResumeImportData.*;

@Repository
public class ResumeImportStore {
    private static final String META = "id, original_name, media_type, byte_count, created_at";
    private static final TypeReference<Map<String, String>> FIELDS = new TypeReference<>() {};
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final ObjectMapper json;

    ResumeImportStore(JdbcTemplate jdbc, DataSource dataSource, ObjectMapper json) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.json = json;
    }

    @PostConstruct
    void initialize() {
        new ResourceDatabasePopulator(new ClassPathResource("schema/resume-import.sql")).execute(dataSource);
    }

    List<Source> list() {
        return jdbc.query("SELECT " + META + " FROM gj_resume_import ORDER BY created_at DESC, id DESC LIMIT 100",
                (rs, row) -> source(rs));
    }

    public record VersionReference(String sourceId, String versionId, String label, long createdAt) {}

    /** Metadata only. Trial runs never need to read a draft, original, or contact fields. */
    public List<VersionReference> recentConfirmedVersions() {
        return jdbc.query("""
                SELECT import_id, id, label, created_at
                FROM gj_resume_version ORDER BY created_at DESC, id DESC LIMIT 100
                """, (rs, row) -> reference(rs));
    }

    public Optional<VersionReference> confirmedVersion(String sourceId, String versionId) {
        return jdbc.query("""
                SELECT import_id, id, label, created_at
                FROM gj_resume_version WHERE import_id=? AND id=?
                """, (rs, row) -> reference(rs), sourceId, versionId).stream().findFirst();
    }

    private static VersionReference reference(ResultSet rs) throws SQLException {
        return new VersionReference(rs.getString("import_id"), rs.getString("id"),
                rs.getString("label"), rs.getLong("created_at"));
    }

    Detail store(String name, String mime, byte[] original, Recognition recognition) {
        var id = UUID.randomUUID().toString();
        long created = System.currentTimeMillis();
        Map<String, String> draft = new LinkedHashMap<>();
        recognition.suggestions().forEach((field, suggestion) -> draft.put(field, suggestion.value()));
        jdbc.update("""
                INSERT INTO gj_resume_import
                    (id, original_name, media_type, original, byte_count, recognition_json, draft_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, name, mime, original, original.length, encode(recognition), encode(draft), created);
        return new Detail(new Source(id, name, mime, original.length, created), recognition, draft, List.of());
    }

    Detail find(String id) {
        var record = jdbc.query("SELECT " + META + ", recognition_json, draft_json FROM gj_resume_import WHERE id=?",
                (rs, row) -> new Detail(source(rs),
                        decode(rs.getString("recognition_json"), new TypeReference<Recognition>() {}),
                        decode(rs.getString("draft_json"), FIELDS), List.of()), id)
                .stream().findFirst().orElseThrow(ResumeImportStore::notFound);
        var versions = jdbc.query("""
                SELECT id, label, fields_json, created_at
                FROM gj_resume_version WHERE import_id=? ORDER BY created_at DESC, id DESC
                """, (rs, row) -> readVersion(rs), id);
        return new Detail(record.source(), record.recognition(), record.draft(), versions);
    }

    Optional<Version> confirmedSnapshot(String sourceId, String versionId) {
        return jdbc.query("""
                SELECT id, label, fields_json, created_at FROM gj_resume_version WHERE import_id=? AND id=?
                """, (rs, row) -> readVersion(rs), sourceId, versionId).stream().findFirst();
    }

    /** 按版本 ID 读取已核对快照（供投递页绑定简历与 AI 匹配使用）。 */
    public Optional<Version> findConfirmedVersionById(String versionId) {
        if (versionId == null || versionId.isBlank()) {
            return Optional.empty();
        }
        return jdbc.query("""
                SELECT id, label, fields_json, created_at FROM gj_resume_version WHERE id=?
                """, (rs, row) -> readVersion(rs), versionId.trim()).stream().findFirst();
    }

    private Version readVersion(ResultSet rs) throws SQLException {
        return new Version(rs.getString("id"), rs.getString("label"),
                decode(rs.getString("fields_json"), FIELDS), rs.getLong("created_at"));
    }

    void saveDraft(String id, Map<String, String> fields) {
        if (jdbc.update("UPDATE gj_resume_import SET draft_json=? WHERE id=?", encode(fields), id) == 0) {
            throw notFound();
        }
    }

    Version appendVersion(String sourceId, String label, Map<String, String> fields) {
        return appendVersion(sourceId, UUID.randomUUID().toString(), label, fields);
    }

    Version appendVersion(String sourceId, String versionId, String label, Map<String, String> fields) {
        var version = new Version(versionId, label, fields, System.currentTimeMillis());
        // A snapshot is insert-only, and the source must exist in the same SQL statement.
        int written = jdbc.update("""
                INSERT INTO gj_resume_version (id, import_id, label, fields_json, created_at)
                SELECT ?, id, ?, ?, ? FROM gj_resume_import WHERE id=?
                ON CONFLICT(id) DO NOTHING
                """, version.id(), label, encode(fields), version.createdAt(), sourceId);
        if (written == 1) return version;
        if (Boolean.FALSE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM gj_resume_import WHERE id=?)",
                Boolean.class, sourceId))) throw notFound();
        return confirmedSnapshot(sourceId, versionId)
                .filter(same -> same.label().equals(label) && same.fields().equals(fields))
                .orElseThrow(() -> problem(HttpStatus.CONFLICT, "这个建议已另存过不同内容。请刷新版本列表后重新预览。"));
    }

    Original original(String id) {
        return jdbc.query("SELECT media_type, original FROM gj_resume_import WHERE id=?",
                (rs, row) -> new Original(rs.getString("media_type"), rs.getBytes("original")), id)
                .stream().findFirst().orElseThrow(ResumeImportStore::notFound);
    }

    private static Source source(ResultSet rs) throws SQLException {
        return new Source(rs.getString("id"), rs.getString("original_name"), rs.getString("media_type"),
                rs.getInt("byte_count"), rs.getLong("created_at"));
    }

    private static Problem notFound() {
        return problem(HttpStatus.NOT_FOUND, "找不到这份简历原件。");
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法保存简历数据", e);
        }
    }

    private <T> T decode(String value, TypeReference<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取已保存的简历数据", e);
        }
    }
}
