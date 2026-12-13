package com.notifyhub.core.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 notify-core 数据源已开启 MySQL JDBC 真批处理（rewriteBatchedStatements=true），
 * 并核实驱动在真实连接上生效且批量 INSERT / 条件 UPDATE 行为符合预期。
 */
@SpringBootTest
@ActiveProfiles("test")
class DatasourceBatchConfigTest {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldEnableRewriteBatchedStatementsOnMysqlConnection() throws Exception {
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        String jdbcUrl = hikari.getJdbcUrl();
        assertNotNull(jdbcUrl);
        assertTrue(jdbcUrl.contains("rewriteBatchedStatements=true"),
                "HikariDataSource JDBC URL must contain rewriteBatchedStatements=true, actual: " + jdbcUrl);

        try (Connection connection = dataSource.getConnection()) {
            String metaUrl = connection.getMetaData().getURL();
            assertNotNull(metaUrl);
            assertTrue(metaUrl.contains("rewriteBatchedStatements=true"),
                    "Active JDBC connection URL must contain rewriteBatchedStatements=true, actual: " + metaUrl);

            // mysql-connector-j 为 runtime 依赖，使用反射读取驱动内部生效后的属性状态
            Class<?> mysqlConnClass = Class.forName("com.mysql.cj.jdbc.JdbcConnection");
            Object mysqlConn = connection.unwrap(mysqlConnClass);
            Object propertySet = mysqlConnClass.getMethod("getPropertySet").invoke(mysqlConn);
            Method getBooleanProperty = propertySet.getClass().getMethod("getBooleanProperty", String.class);
            Object runtimeProp = getBooleanProperty.invoke(propertySet, "rewriteBatchedStatements");
            Object enabled = runtimeProp.getClass().getMethod("getValue").invoke(runtimeProp);

            assertEquals(Boolean.TRUE, enabled,
                    "MySQL Connector/J runtime property rewriteBatchedStatements should be true");
        }
    }

    @Test
    @Transactional
    void shouldRewriteBatchInsertAndPreserveConditionalUpdateRowCounts() {
        String prefix = "batch_cfg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        int batchSize = 5; // 超过 Connector/J 重写阈值（>3），触发多值 INSERT 重写
        List<Object[]> insertArgs = new ArrayList<>(batchSize);
        List<String> messageIds = new ArrayList<>(batchSize);
        for (int i = 0; i < batchSize; i++) {
            String msgId = prefix + "_m_" + i;
            String bizId = prefix + "_b_" + i;
            messageIds.add(msgId);
            insertArgs.add(new Object[]{msgId, bizId, "SMS_LOGIN_OTP", "1380013800" + i, "测试批处理文案-" + i, 10});
        }

        int[] insertCounts = jdbcTemplate.batchUpdate(
                "INSERT INTO msg_record (message_id, biz_id, template_code, receiver, rendered_content, status) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                insertArgs
        );
        assertEquals(batchSize, insertCounts.length);
        // rewriteBatchedStatements=true 将 5 条 INSERT 重写为单条多值 INSERT，驱动返回 Statement.SUCCESS_NO_INFO(-2)
        for (int count : insertCounts) {
            assertEquals(Statement.SUCCESS_NO_INFO, count,
                    "Rewritten multi-value batch INSERT should return Statement.SUCCESS_NO_INFO (-2)");
        }

        // 构造 4 条条件更新（3 条命中 10->20，1 条不存在应返回 0），验证重写模式下条件更新仍能精确返回逐条影响行数
        List<Object[]> updateArgs = List.of(
                new Object[]{20, messageIds.get(0), 20},
                new Object[]{20, messageIds.get(1), 20},
                new Object[]{20, messageIds.get(2), 20},
                new Object[]{20, prefix + "_missing", 20}
        );
        int[] updateCounts = jdbcTemplate.batchUpdate(
                "UPDATE msg_record SET status = ? WHERE message_id = ? AND status NOT IN (30, 40) AND status < ?",
                updateArgs
        );
        assertArrayEquals(new int[]{1, 1, 1, 0}, updateCounts);
    }
}
