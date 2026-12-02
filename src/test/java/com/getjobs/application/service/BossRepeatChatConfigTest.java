package com.getjobs.application.service;

import com.getjobs.application.entity.BossConfigEntity;
import com.getjobs.application.mapper.BossConfigMapper;
import com.getjobs.application.mapper.BossJobDataMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BossRepeatChatConfigTest {
    @TempDir Path directory;

    @Test
    void migratesOldDatabaseWithoutLosingSettingsAndKeepsEnabledValueOnRestart() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + directory.resolve("test.db"));
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        Configuration config = new Configuration(new Environment("test", new JdbcTransactionFactory(), source));
        config.addMapper(BossJobDataMapper.class);
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(config);

        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE boss_config (id INTEGER PRIMARY KEY, say_hi TEXT)");
            statement.execute("INSERT INTO boss_config VALUES (1, '原有招呼语')");
        }

        try (SqlSession session = factory.openSession(true)) {
            BossJobDataMapper jobDataMapper = session.getMapper(BossJobDataMapper.class);
            BossService service = new BossService(null, null, null, null, jobDataMapper, transactions);
            service.ensureRepeatChatColumn();
        }

        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("SELECT say_hi, allow_repeat_chat FROM boss_config")) {
                assertTrue(rows.next());
                assertEquals("原有招呼语", rows.getString(1));
                assertEquals(0, rows.getInt(2));
            }
            statement.execute("UPDATE boss_config SET allow_repeat_chat = 1");
            statement.execute("UPDATE boss_config SET repeat_chat_messages = '用户编辑的消息'");
        }

        try (SqlSession session = factory.openSession(true)) {
            BossJobDataMapper jobDataMapper = session.getMapper(BossJobDataMapper.class);
            BossService service = new BossService(null, null, null, null, jobDataMapper, transactions);
            service.ensureRepeatChatColumn();
        }

        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("SELECT allow_repeat_chat, repeat_chat_messages FROM boss_config")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
                assertEquals("用户编辑的消息", rows.getString(2));
            }
        }
    }

    @Test
    void selectiveSaveAcceptsBothSwitchValuesAndPreservesOmittedValue() {
        BossConfigMapper mapper = mock(BossConfigMapper.class);
        BossConfigEntity existing = new BossConfigEntity();
        existing.setId(1L);
        existing.setAllowRepeatChat(0);
        when(mapper.selectOne(any())).thenReturn(existing);
        BossService service = new BossService(null, null, mapper, null, null, mock(TransactionTemplate.class));
        BossConfigEntity patch = new BossConfigEntity();
        patch.setAllowRepeatChat(1);
        patch.setRepeatChatMessages("第一条\n第二条");
        assertEquals(1, service.saveOrUpdateFirstSelective(patch).getAllowRepeatChat());
        assertEquals("第一条\n第二条", existing.getRepeatChatMessages());
        assertEquals(1, service.saveOrUpdateFirstSelective(new BossConfigEntity()).getAllowRepeatChat());
        assertEquals("第一条\n第二条", existing.getRepeatChatMessages());
        patch.setRepeatChatMessages("");
        patch.setAllowRepeatChat(0);
        assertEquals(0, service.saveOrUpdateFirstSelective(patch).getAllowRepeatChat());
        assertEquals("", existing.getRepeatChatMessages());
    }
}
