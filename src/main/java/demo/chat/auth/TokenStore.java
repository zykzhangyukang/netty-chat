package demo.chat.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import demo.chat.dao.Db;
import demo.chat.dao.TokenMapper;

/**
 * token 存储:SQLite 持久化加内存缓存,重启后 token 仍然有效。
 * 库里只存 token 的 SHA-256 哈希,不存明文。
 */
public final class TokenStore {
    private static final Logger LOG = LoggerFactory.getLogger(TokenStore.class);

    private static final class Entry {
        final Principal principal;
        final long expireAt;

        Entry(Principal principal, long expireAt) {
            this.principal = principal;
            this.expireAt = expireAt;
        }
    }

    private final Map<String, Entry> cache = new ConcurrentHashMap<String, Entry>();
    private final Object[] tokenLocks = new Object[64];
    private final SecureRandom random = new SecureRandom();
    private final Db db;
    private final long ttlMs;

    public TokenStore(Db db, long ttlMs) {
        this.db = db;
        this.ttlMs = ttlMs;
        for (int i = 0; i < tokenLocks.length; i++) {
            tokenLocks[i] = new Object();
        }
    }

    private Object lockFor(String hash) {
        return tokenLocks[(hash.hashCode() & Integer.MAX_VALUE) % tokenLocks.length];
    }

    public String issue(Principal p) {
        byte[] buf = new byte[24];
        random.nextBytes(buf);
        StringBuilder sb = new StringBuilder();
        for (byte b : buf) {
            sb.append(String.format("%02x", b));
        }
        String token = sb.toString();
        final String hash = sha256(token);
        final long expireAt = System.currentTimeMillis() + ttlMs;
        db.write(s -> s.getMapper(TokenMapper.class).insert(hash, p.externalId, p.name, p.avatar, expireAt));
        cache.put(hash, new Entry(p, expireAt));
        return token;
    }

    /** 返回身份,不存在或已过期返回 null。先查缓存,未命中再查库。 */
    public Principal get(String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        final String hash = sha256(token);
        synchronized (lockFor(hash)) {
            Entry e = cache.get(hash);
            if (e == null) {
                TokenMapper.TokenRow row = db.read(s -> s.getMapper(TokenMapper.class).find(hash));
                if (row == null) {
                    return null;
                }
                e = new Entry(new Principal(row.externalId, row.name, row.avatar), row.expireAt);
                cache.put(hash, e);
                LOG.debug("token loaded from db: user={}", row.externalId);
            }
            if (e.expireAt < System.currentTimeMillis()) {
                cache.remove(hash);
                db.write(s -> s.getMapper(TokenMapper.class).delete(hash));
                return null;
            }
            return e.principal;
        }
    }

    public void remove(String token) {
        if (token == null) {
            return;
        }
        final String hash = sha256(token);
        synchronized (lockFor(hash)) {
            db.write(s -> s.getMapper(TokenMapper.class).delete(hash));
            cache.remove(hash);
        }
    }

    /** 清理过期条目,由定时任务调用。 */
    public void sweep() {
        final long now = System.currentTimeMillis();
        cache.entrySet().removeIf(en -> en.getValue().expireAt < now);
        int removed = db.write(s -> s.getMapper(TokenMapper.class).deleteExpired(now));
        if (removed > 0) {
            LOG.info("expired tokens swept: {}", removed);
        }
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
