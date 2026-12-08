package com.example.scss.cache;

import com.example.scss.mapper.CourseCacheVersionMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

@Execution(ExecutionMode.SAME_THREAD)
class CourseCacheVersionStoreMySqlTest {
    private static final String DATABASE = "scss_cache_it";
    private static final String USER = "scss_cache_test";
    private static final String URL = "jdbc:mysql://127.0.0.1:3306/scss_cache_it";
    private static final Path MIGRATION = Path.of("db/migrations/001-course-cache-version.sql");
    private static final String ROLE = "`[A-Za-z0-9_%-]+`@`[A-Za-z0-9_.:%-]+`";
    private static final Pattern ROLE_LIST = Pattern.compile(ROLE + "(?:,\\s*" + ROLE + ")*");
    private static final Pattern SCHEMA_GRANT =
            Pattern.compile("GRANT ([A-Z ,]+) ON `([^`]+)`\\.\\* TO `scss_cache_test`@`[^`]+`");

    @Test
    void migrationIsRepeatableAndPreservesVersion() throws Exception {
        withOwnedTable((connection, sql) -> {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(MIGRATION));
            assertVersion(sql, 0);
            assertEquals(1, sql.executeUpdate(
                    "UPDATE course_cache_version SET version = version + 1 WHERE id = 1"));
            assertVersion(sql, 1);
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(MIGRATION));
            assertVersion(sql, 1);
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class ReadTestConfig {}

    @Test
    void missingVersionRowRejectsRead() throws Exception {
        withOwnedTable((connection, sql) -> {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(MIGRATION));
            var dataSource = new SingleConnectionDataSource(connection, true);
            try (var context = openContext(dataSource)) {
                var mapper = context.getBean(CourseCacheVersionMapper.class);
                var store = context.getBean(CourseCacheVersionStore.class);
                assertTrue(AopUtils.isAopProxy(store));
                assertEquals(1, sql.executeUpdate("UPDATE course_cache_version SET version = 7 WHERE id = 1"));
                assertEquals(7L, mapper.selectVersion());
                assertEquals(7L, store.readCurrentVersion());
                assertEquals(1, sql.executeUpdate("UPDATE course_cache_version SET id = 2 WHERE id = 1"));
                assertAll(
                        () -> assertThrows(IllegalStateException.class, mapper::selectVersion),
                        () -> assertThrows(IllegalStateException.class, store::readCurrentVersion));
            }
        });
    }

    @Test
    void missingVersionRowRejectsAdvance() throws Exception {
        withVersionAndMarkerTables((connection, sql) -> {
            assertEquals(1, sql.executeUpdate("DELETE FROM course_cache_version WHERE id = 1"));
            var dataSource = new SingleConnectionDataSource(connection, true);
            var jdbc = new JdbcTemplate(dataSource);
            try (var context = openContext(dataSource)) {
                var transaction = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
                var store = context.getBean(CourseCacheVersionStore.class);
                assertTrue(AopUtils.isAopProxy(store));
                assertAll(
                        () -> assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
                            assertEquals(1, jdbc.update("INSERT INTO course_cache_advance_test_marker (id) VALUES (1)"));
                            store.advanceInCurrentTransaction();
                        })),
                        () -> transaction.executeWithoutResult(status -> assertAll(
                                () -> assertEquals(0L, jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM course_cache_advance_test_marker", Long.class)),
                                () -> assertEquals(0L, jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM course_cache_version WHERE id = 1", Long.class)))));
            }
        });
    }

    @Test
    void advanceRollsBackWithTransaction() throws Exception {
        withVersionAndMarkerTables((connection, sql) -> {
            assertVersion(sql, 0);
            var dataSource = new SingleConnectionDataSource(connection, true);
            var jdbc = new JdbcTemplate(dataSource);
            try (var context = openContext(dataSource)) {
                var transaction = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
                var store = context.getBean(CourseCacheVersionStore.class);
                assertTrue(AopUtils.isAopProxy(store));

                assertThrows(RollbackProbeException.class, () -> transaction.executeWithoutResult(status -> {
                    assertEquals(1, jdbc.update("INSERT INTO course_cache_advance_test_marker (id) VALUES (1)"));
                    assertEquals(1L, store.advanceInCurrentTransaction());
                    throw new RollbackProbeException();
                }));

                transaction.executeWithoutResult(status -> assertAll(
                        () -> assertTrue(status.isNewTransaction()),
                        () -> assertEquals(0L, jdbc.queryForObject(
                                "SELECT version FROM course_cache_version WHERE id = 1", Long.class)),
                        () -> assertEquals(0L, jdbc.queryForObject(
                                "SELECT COUNT(*) FROM course_cache_advance_test_marker", Long.class))));
            }
        });
    }

    private static final class RollbackProbeException extends RuntimeException {}

    private static void withVersionAndMarkerTables(TableTest test) throws Exception {
        withOwnedTable((connection, sql) -> {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(MIGRATION));
            sql.executeUpdate("CREATE TABLE course_cache_advance_test_marker (id INT PRIMARY KEY) ENGINE=InnoDB");
            try {
                test.run(connection, sql);
            } finally {
                sql.executeUpdate("DROP TABLE course_cache_advance_test_marker");
                assertEquals("0", scalar(sql, """
                        SELECT COUNT(*) FROM information_schema.tables
                        WHERE table_schema = DATABASE() AND table_name = 'course_cache_advance_test_marker'
                        """));
            }
        });
    }

    private static AnnotationConfigApplicationContext openContext(SingleConnectionDataSource dataSource) throws Exception {
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        SqlSessionFactory sessions = factory.getObject();
        var mapperFactory = new MapperFactoryBean<>(CourseCacheVersionMapper.class);
        mapperFactory.setSqlSessionFactory(sessions);
        mapperFactory.afterPropertiesSet();

        var context = new AnnotationConfigApplicationContext();
        context.register(ReadTestConfig.class, CourseCacheVersionStore.class);
        context.getBeanFactory().registerSingleton("versionMapper", mapperFactory.getObject());
        context.getBeanFactory().registerSingleton("transactionManager", new DataSourceTransactionManager(dataSource));
        context.refresh();
        return context;
    }

    @FunctionalInterface
    private interface TableTest {
        void run(Connection connection, Statement sql) throws Exception;
    }

    private static void withOwnedTable(TableTest test) throws Exception {
        String url = required("SCSS_CACHE_IT_JDBC_URL");
        String username = required("SCSS_CACHE_IT_USERNAME");
        String password = required("SCSS_CACHE_IT_PASSWORD");
        assertTrue(URL.equals(url) && USER.equals(username), "Unexpected test database endpoint or account");

        try (Connection connection = connect(url, username, password);
             Statement sql = connection.createStatement()) {
            verifyIdentityAndGrants(sql);
            assertTrue(Files.isRegularFile(MIGRATION), "Missing migration: " + MIGRATION);
            // MySQL releases this session lock when the connection closes, including on failure.
            assertEquals("1", scalar(sql, "SELECT GET_LOCK('scss_cache_it.course_cache_version.test', 5)"));
            assertEquals("0", scalar(sql, """
                    SELECT COUNT(*) FROM information_schema.tables
                    WHERE table_schema = DATABASE() AND table_name = 'course_cache_version'
                    """), "Refusing to use or remove a pre-existing table");
            try {
                test.run(connection, sql);
            } finally {
                sql.executeUpdate("DROP TABLE IF EXISTS scss_cache_it.course_cache_version");
                assertEquals("0", scalar(sql, """
                        SELECT COUNT(*) FROM information_schema.tables
                        WHERE table_schema = DATABASE() AND table_name = 'course_cache_version'
                        """));
            }
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        assertTrue(value != null && !value.isBlank(), "Missing environment variable: " + name);
        return value;
    }

    private static Connection connect(String url, String username, String password) throws SQLException {
        try {
            return DriverManager.getConnection(url, username, password);
        } catch (SQLException failure) {
            throw new SQLException("Test database connection failed", failure.getSQLState(), failure.getErrorCode());
        }
    }

    private static void verifyIdentityAndGrants(Statement sql) throws SQLException {
        assertEquals(DATABASE, scalar(sql, "SELECT DATABASE()"));
        assertTrue(scalar(sql, "SELECT CURRENT_USER()").matches("scss_cache_test@[^@]+"),
                "Unexpected authenticated account");
        String roles = scalar(sql, "SELECT CURRENT_ROLE()");
        boolean hasRoles = !"NONE".equals(roles);
        if (hasRoles) {
            assertTrue(ROLE_LIST.matcher(roles).matches(), "Unrecognized active role list");
        }
        boolean literalNames = "1".equals(scalar(sql, "SELECT @@GLOBAL.partial_revokes"));
        String query = hasRoles ? "SHOW GRANTS FOR CURRENT_USER USING " + roles : "SHOW GRANTS FOR CURRENT_USER";
        Set<String> privileges = new HashSet<>();
        try (ResultSet grants = sql.executeQuery(query)) {
            while (grants.next()) {
                String grant = grants.getString(1);
                if (grant.matches("GRANT USAGE ON \\*\\.\\* TO `scss_cache_test`@`[^`]+`")) {
                    continue;
                }
                if (hasRoles && grant.matches("GRANT " + ROLE_LIST.pattern()
                        + " TO `scss_cache_test`@`[^`]+`")) {
                    continue; // Effective privileges of active roles are expanded by USING.
                }
                Matcher scoped = SCHEMA_GRANT.matcher(grant);
                assertTrue(scoped.matches(), "Unverified or excessive account privilege");
                String expectedScope = literalNames ? DATABASE : DATABASE.replace("_", "\\_");
                assertTrue(expectedScope.equals(scoped.group(2)), "Grant is not limited to the exact test schema");
                privileges.addAll(Arrays.asList(scoped.group(1).split(", ")));
            }
        }
        assertTrue(privileges.contains("ALL PRIVILEGES")
                        || privileges.containsAll(Set.of("CREATE", "DROP", "SELECT", "INSERT", "UPDATE")),
                "Missing required test schema privileges");
    }

    private static String scalar(Statement sql, String query) throws SQLException {
        try (ResultSet rows = sql.executeQuery(query)) {
            assertTrue(rows.next(), "Expected one verification row");
            String value = rows.getString(1);
            assertFalse(rows.next(), "Unexpected additional verification row");
            return value;
        }
    }

    private static void assertVersion(Statement sql, long expected) throws SQLException {
        try (ResultSet rows = sql.executeQuery("SELECT id, version FROM course_cache_version")) {
            assertTrue(rows.next(), "Missing version row");
            assertEquals(1, rows.getLong("id"));
            assertEquals(expected, rows.getLong("version"));
            assertFalse(rows.wasNull(), "Version must be non-null");
            assertFalse(rows.next(), "Expected exactly one version row");
        }
    }
}
