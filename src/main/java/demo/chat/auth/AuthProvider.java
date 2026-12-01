package demo.chat.auth;

/**
 * 用户认证抽象。聊天核心只依赖这个接口,接入业务系统时新增实现即可。
 * 实现可能访问网络或数据库,调用方必须在业务线程池中调用,不能在 Netty IO 线程中调用。
 */
public interface AuthProvider {

    /** 账号密码登录并换取连接凭证。统一走 SSO 的实现可以抛出 UnsupportedOperationException。 */
    LoginResult login(String username, String password) throws AuthException;

    /** 校验连接凭证,失败抛出 AuthException。WebSocket 握手和 HTTP 接口都会调用。 */
    Principal verify(String token) throws AuthException;

    /** 登出,使凭证失效。 */
    void logout(String token);
}
