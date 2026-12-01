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
        Set<Channel> set = online.get(userId);
        if (set == null) {
            Set<Channel> fresh = ConcurrentHashMap.newKeySet();
            set = online.putIfAbsent(userId, fresh);
            if (set == null) {
                set = fresh;
            }
        }
        set.add(ch);
    }

    void remove(long userId, Channel ch) {
        Set<Channel> set = online.get(userId);
        if (set != null) {
            set.remove(ch);
            if (set.isEmpty()) {
                online.remove(userId, set);
            }
        }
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
