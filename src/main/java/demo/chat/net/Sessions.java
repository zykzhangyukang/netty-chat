package demo.chat.net;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonObject;

import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;

/** 在线表:userId 到该用户所有连接(多设备)。单节点内存实现,多节点时可替换为带转发的实现。 */
public final class Sessions {
    private final Map<Long, Set<Channel>> online = new ConcurrentHashMap<Long, Set<Channel>>();

    void add(long userId, Channel ch) {
        online.compute(userId, (id, set) -> {
            if (set == null) { set = ConcurrentHashMap.newKeySet(); }
            set.add(ch);
            return set;
        });
    }

    void remove(long userId, Channel ch) {
        online.computeIfPresent(userId, (id, set) -> {
            set.remove(ch);
            return set.isEmpty() ? null : set;
        });
    }

    public boolean isOnline(long userId) {
        Set<Channel> set = online.get(userId);
        return set != null && !set.isEmpty();
    }

    public int connectionCount() {
        int n = 0;
        for (Set<Channel> s : online.values()) {
            n += s.size();
        }
        return n;
    }

    /** 登出时断开使用该 token 的所有设备,不影响同一用户的其他登录。 */
    void revokeToken(String token) {
        if (token == null) {
            return;
        }
        for (Set<Channel> set : online.values()) {
            for (Channel ch : set) {
                SessionUser session = ch.attr(SessionUser.KEY).get();
                if (session != null && token.equals(session.token)) {
                    ch.close();
                }
            }
        }
    }

    /** 推送给用户的所有在线设备。慢连接积压过多时跳过,避免撑爆内存。 */
    void push(long userId, JsonObject msg) {
        Set<Channel> set = online.get(userId);
        if (set == null) {
            return;
        }
        String text = msg.toString();
        for (Channel ch : set) {
            send(ch, text);
        }
    }

    void push(Collection<Long> userIds, JsonObject msg) {
        String text = msg.toString();
        for (Long id : userIds) {
            Set<Channel> set = online.get(id);
            if (set != null) {
                for (Channel ch : set) {
                    send(ch, text);
                }
            }
        }
    }

    static void send(Channel ch, String text) {
        if (!ch.isActive()) {
            return;
        }
        if (!ch.isWritable()) {
            // 对端读得太慢,出站缓冲已满:断开它,客户端重连后会补发
            ch.close();
            return;
        }
        ch.writeAndFlush(new TextWebSocketFrame(text));
    }

    Collection<Long> onlineUsers() {
        return Collections.unmodifiableSet(online.keySet());
    }
}
