package demo.chat.auth;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.regex.Pattern;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import demo.chat.dao.AccountMapper;
import demo.chat.dao.Db;
import demo.chat.dao.LocalAccount;

/**
 * 本地账号实现,用于独立运行和开发。账号不存在时自动注册(demo 行为,生产环境应关闭)。
 * 对接业务系统时,新增 AuthProvider 的其他实现并在配置里切换即可。
 */
public final class LocalAuthProvider implements AuthProvider {
    private static final Logger LOG = LoggerFactory.getLogger(LocalAuthProvider.class);
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_\\u4e00-\\u9fa5]{2,20}$");
    private static final int ITERATIONS = 60000;

    private final Db db;
    private final TokenStore tokens;
    private final boolean autoRegister;
    private final SecureRandom random = new SecureRandom();

    public LocalAuthProvider(Db db, TokenStore tokens, boolean autoRegister) {
        this.db = db;
        this.tokens = tokens;
        this.autoRegister = autoRegister;
    }

    @Override
    public LoginResult login(String username, String password) {
        if (username == null || !NAME.matcher(username).matches()) {
            throw new AuthException("用户名需为 2-20 位字母、数字、下划线或汉字");
        }
        if (password == null || password.length() < 6 || password.length() > 64) {
            throw new AuthException("密码长度需为 6-64 位");
        }
        LocalAccount acc = db.read(s -> s.getMapper(AccountMapper.class).findByUsername(username));
        if (acc == null) {
            if (!autoRegister) {
                throw new AuthException("用户名或密码错误");
            }
            acc = register(username, password);
            LOG.info("account registered: username={} id={}", username, acc.id);
        } else if (!matches(password, acc)) {
            throw new AuthException("用户名或密码错误");
        }
        Principal p = new Principal(String.valueOf(acc.id), acc.username, null);
        return new LoginResult(tokens.issue(p), p);
    }

    private LocalAccount register(String username, String password) {
        final LocalAccount a = new LocalAccount();
        a.username = username;
        a.salt = newSalt();
        a.pwdHash = hash(password, a.salt);
        a.createdAt = System.currentTimeMillis();
        try {
            db.write(s -> s.getMapper(AccountMapper.class).insert(a));
            return a;
        } catch (RuntimeException e) {
            // 并发注册同名账号:唯一约束冲突,转为按已有账号校验
            LocalAccount exist = db.read(s -> s.getMapper(AccountMapper.class).findByUsername(username));
            if (exist != null && matches(password, exist)) {
                return exist;
            }
            throw new AuthException("用户名或密码错误");
        }
    }

    @Override
    public Principal verify(String token) {
        Principal p = tokens.get(token);
        if (p == null) {
            throw new AuthException("登录已失效,请重新登录");
        }
        return p;
    }

    @Override
    public void logout(String token) {
        LOG.info("logout: token revoked");
        tokens.remove(token);
    }

    private boolean matches(String password, LocalAccount acc) {
        // 常量时间比较,避免时序侧信道
        return MessageDigest.isEqual(hash(password, acc.salt).getBytes(), acc.pwdHash.getBytes());
    }

    private String newSalt() {
        byte[] b = new byte[16];
        random.nextBytes(b);
        return hex(b);
    }

    private static String hash(String password, String salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt.getBytes("UTF-8"), ITERATIONS, 256);
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return hex(f.generateSecret(spec).getEncoded());
        } catch (GeneralSecurityException | java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }
}
