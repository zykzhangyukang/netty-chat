package demo.chat.net;

import io.netty.util.AttributeKey;

/** 绑定在 Channel 上的已认证用户。消息里的身份一律取自这里,不信任客户端自报。 */
final class SessionUser {
    static final AttributeKey<SessionUser> KEY = AttributeKey.valueOf("sessionUser");

    final long id;
    final String name;
    final String token;

    SessionUser(long id, String name, String token) {
        this.id = id;
        this.name = name;
        this.token = token;
    }
}
