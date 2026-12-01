package demo.chat.dao;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.sql.Connection;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import org.apache.ibatis.datasource.pooled.PooledDataSource;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;

/**
 * SQLite + MyBatis。SQLite 同一时刻只允许一个写事务,
 * 所以所有写操作经过同一把锁串行执行,读操作并发进行(WAL 模式下读写互不阻塞)。
 */
public final class Db {
    private final SqlSessionFactory factory;
    private final ReentrantLock writeLock = new ReentrantLock();

    public Db(String path) {
        File f = new File(path).getAbsoluteFile();
        if (f.getParentFile() != null) {
            f.getParentFile().mkdirs();
        }
        String url = "jdbc:sqlite:" + f.getPath()
                + "?journal_mode=WAL&synchronous=NORMAL&busy_timeout=5000&foreign_keys=on";
        PooledDataSource ds = new PooledDataSource("org.sqlite.JDBC", url, null, null);
        ds.setPoolMaximumActiveConnections(8);
        ds.setPoolMaximumIdleConnections(4);

        Configuration cfg = new Configuration(new Environment("chat", new JdbcTransactionFactory(), ds));
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(ChatMapper.class);
        cfg.addMapper(AccountMapper.class);
        cfg.addMapper(TokenMapper.class);
        this.factory = new SqlSessionFactoryBuilder().build(cfg);
        initSchema();
    }

    private void initSchema() {
        writeLock.lock();
        try (SqlSession s = factory.openSession(true);
             InputStream in = Db.class.getResourceAsStream("/schema.sql")) {
            Connection c = s.getConnection();
            ScriptRunner runner = new ScriptRunner(c);
            runner.setLogWriter(null);
            runner.setStopOnError(true);
            Reader r = new InputStreamReader(in, "UTF-8");
            runner.runScript(r);
            addColumnIfMissing(c, "conv", "notice", "TEXT");
            addColumnIfMissing(c, "conv", "notice_at", "INTEGER");
            addColumnIfMissing(c, "conv_member", "pinned", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(c, "conv_member", "settings_version", "INTEGER NOT NULL DEFAULT 0");
            // 旧库只有"当前公告",补一条进历史表(仅对还没有历史的群执行)
            try (java.sql.Statement st = c.createStatement()) {
                st.executeUpdate("INSERT INTO conv_notice(conv_id, author_id, content, created_at) "
                        + "SELECT id, COALESCE(owner_id, 0), notice, COALESCE(notice_at, created_at) FROM conv "
                        + "WHERE notice IS NOT NULL AND notice <> '' "
                        + "AND NOT EXISTS (SELECT 1 FROM conv_notice n WHERE n.conv_id = conv.id)");
            }
        } catch (Exception e) {
            throw new IllegalStateException("init schema failed", e);
        } finally {
            writeLock.unlock();
        }
    }

    /** CREATE TABLE IF NOT EXISTS 不会给旧库补列,这里按需 ALTER。 */
    private static void addColumnIfMissing(Connection c, String table, String column, String type)
            throws java.sql.SQLException {
        try (java.sql.Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return;
                }
            }
        }
        try (java.sql.Statement st = c.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        }
    }

    public <T> T read(Function<SqlSession, T> fn) {
        try (SqlSession s = factory.openSession(true)) {
            return fn.apply(s);
        }
    }

    /** 在写锁内执行并提交事务,抛异常则回滚。 */
    public <T> T write(Function<SqlSession, T> fn) {
        writeLock.lock();
        try (SqlSession s = factory.openSession(false)) {
            try {
                T r = fn.apply(s);
                s.commit();
                return r;
            } catch (RuntimeException e) {
                s.rollback();
                throw e;
            }
        } finally {
            writeLock.unlock();
        }
    }
}
