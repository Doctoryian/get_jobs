package com.getjobspreview;

import com.getjobs.application.entity.AiEntity;
import com.getjobs.application.service.AiContentStore;
import com.getjobs.application.service.AppConfigStore;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Windows 桌面独立版的本机 AI 与多渠道通知持久化仓库（仅读写 %LOCALAPPDATA%\GetJob\workspace.db）。
 * 全部语句严格使用参数化占位符，不引入旧招聘平台依赖。
 */
@Repository
final class DesktopConfigRepository implements AppConfigStore, AiContentStore {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    DesktopConfigRepository(DataSource dataSource, JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        var populator = new ResourceDatabasePopulator(new ClassPathResource("schema/desktop-settings.sql"));
        populator.execute(dataSource);
    }

    @Override
    public Map<String, String> getAiConfigs() {
        return transactions.execute(status -> AppConfigStore.super.getAiConfigs());
    }

    @Override
    public String getConfigUpdatedAt(String key) {
        return jdbc.query("SELECT updated_at FROM gj_desktop_config WHERE config_key = ?",
                rs -> rs.next() ? rs.getString(1) : "", key);
    }

    @Override
    public String getConfigValue(String configKey) {
        if (configKey == null || configKey.isBlank()) {
            return null;
        }
        List<String> rows = jdbc.query(
                "SELECT config_value FROM gj_desktop_config WHERE config_key = ?",
                (rs, rowNum) -> rs.getString("config_value"),
                configKey
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public boolean updateConfig(String configKey, String configValue) {
        if (configKey == null || configKey.isBlank()) {
            return false;
        }
        String now = LocalDateTime.now().toString();
        String safeVal = configValue == null ? "" : configValue;
        int affected = jdbc.update(
                "INSERT INTO gj_desktop_config (config_key, config_value, updated_at) VALUES (?, ?, ?) "
                        + "ON CONFLICT(config_key) DO UPDATE SET config_value = excluded.config_value, updated_at = excluded.updated_at",
                configKey, safeVal, now
        );
        return affected > 0;
    }

    @Override
    public List<AiEntity> listAll() {
        return jdbc.query(
                "SELECT id, introduce, prompt, created_at, updated_at FROM gj_desktop_ai_content ORDER BY id ASC",
                (rs, rowNum) -> mapEntity(
                        rs.getLong("id"),
                        rs.getString("introduce"),
                        rs.getString("prompt"),
                        rs.getString("created_at"),
                        rs.getString("updated_at")
                )
        );
    }

    @Override
    public AiEntity findById(Long id) {
        if (id == null) return null;
        List<AiEntity> rows = jdbc.query(
                "SELECT id, introduce, prompt, created_at, updated_at FROM gj_desktop_ai_content WHERE id = ?",
                (rs, rowNum) -> mapEntity(
                        rs.getLong("id"),
                        rs.getString("introduce"),
                        rs.getString("prompt"),
                        rs.getString("created_at"),
                        rs.getString("updated_at")
                ),
                id
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public void insert(AiEntity entity) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime created = entity.getCreatedAt() != null ? entity.getCreatedAt() : now;
        LocalDateTime updated = entity.getUpdatedAt() != null ? entity.getUpdatedAt() : now;
        jdbc.update(
                "INSERT INTO gj_desktop_ai_content (introduce, prompt, created_at, updated_at) VALUES (?, ?, ?, ?)",
                entity.getIntroduce() == null ? "" : entity.getIntroduce(),
                entity.getPrompt() == null ? "" : entity.getPrompt(),
                created.toString(),
                updated.toString()
        );
        Long id = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
        entity.setId(id);
        entity.setCreatedAt(created);
        entity.setUpdatedAt(updated);
    }

    @Override
    public void updateById(AiEntity entity) {
        if (entity == null || entity.getId() == null) return;
        LocalDateTime updated = entity.getUpdatedAt() != null ? entity.getUpdatedAt() : LocalDateTime.now();
        jdbc.update(
                "UPDATE gj_desktop_ai_content SET introduce = ?, prompt = ?, updated_at = ? WHERE id = ?",
                entity.getIntroduce() == null ? "" : entity.getIntroduce(),
                entity.getPrompt() == null ? "" : entity.getPrompt(),
                updated.toString(),
                entity.getId()
        );
        entity.setUpdatedAt(updated);
    }

    @Override
    public int deleteById(Long id) {
        if (id == null) return 0;
        return jdbc.update("DELETE FROM gj_desktop_ai_content WHERE id = ?", id);
    }

    private static AiEntity mapEntity(long id, String introduce, String prompt, String createdAt, String updatedAt) {
        AiEntity entity = new AiEntity();
        entity.setId(id);
        entity.setIntroduce(introduce == null ? "" : introduce);
        entity.setPrompt(prompt == null ? "" : prompt);
        entity.setCreatedAt(parseTime(createdAt));
        entity.setUpdatedAt(parseTime(updatedAt));
        return entity;
    }

    private static LocalDateTime parseTime(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LocalDateTime.parse(raw.trim());
        } catch (Exception ignored) {
            return null;
        }
    }
}
