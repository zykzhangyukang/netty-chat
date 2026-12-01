package demo.chat.net;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import demo.chat.auth.AuthException;
import demo.chat.auth.AuthProvider;
import demo.chat.model.ChatUser;
import demo.chat.model.MemberView;
import demo.chat.model.Msg;
import demo.chat.model.ReadState;
import demo.chat.service.BizException;
import demo.chat.service.ChatService;
import demo.chat.service.ConvItem;
import demo.chat.service.GroupService;
import demo.chat.service.GroupService.Change;
import demo.chat.service.MessageService;
import demo.chat.service.MessageService.HistoryResult;
import demo.chat.service.MessageService.SearchResult;
import demo.chat.service.MessageService.ReadResult;
import demo.chat.service.MessageService.SendResult;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler.ServerHandshakeStateEvent;
import io.netty.handler.timeout.IdleStateEvent;

/** 每个连接一个实例,运行在业务线程池上,可以放心做阻塞的数据库调用。 */
final class WsHandler extends SimpleChannelInboundHandler<TextWebSocketFrame> {
    private static final Logger LOG = LoggerFactory.getLogger(WsHandler.class);

    private final ChatService chat;
    private final MessageService msgs;
    private final GroupService groups;
    private final AuthProvider auth;
    private final Sessions sessions;
    private final RateLimiter limiter = new RateLimiter(40, 5000);
    private SessionUser user;

    WsHandler(ChatService chat, MessageService msgs, GroupService groups, AuthProvider auth, Sessions sessions) {
        this.chat = chat;
        this.msgs = msgs;
        this.groups = groups;
        this.auth = auth;
        this.sessions = sessions;
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt == ServerHandshakeStateEvent.HANDSHAKE_COMPLETE) {
            user = ctx.channel().attr(SessionUser.KEY).get();
            if (user == null) {
                ctx.close();
                return;
            }
            sessions.add(user.id, ctx.channel());
            try {
                auth.verify(user.token);
            } catch (AuthException e) {
                ctx.close();
                return;
            }
            LOG.info("ws connected: user={}({}) remote={} channel={}", user.name, user.id,
                    ctx.channel().remoteAddress(), ctx.channel().id().asShortText());
            sendInit(ctx);
        } else if (evt instanceof IdleStateEvent) {
            LOG.info("ws idle timeout, closing: user={} channel={}", user == null ? "?" : user.id,
                    ctx.channel().id().asShortText());
            ctx.close();
        } else {
            super.userEventTriggered(ctx, evt);
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        if (user != null) {
            sessions.remove(user.id, ctx.channel());
            LOG.info("ws disconnected: user={}({}) channel={}", user.name, user.id,
                    ctx.channel().id().asShortText());
        }
        super.channelInactive(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.warn("ws error: user={} channel={} cause={}", user == null ? "?" : user.id,
                ctx.channel().id().asShortText(), String.valueOf(cause));
        ctx.close();
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, TextWebSocketFrame frame) {
        if (user == null) {
            ctx.close();
            return;
        }
        JsonObject req;
        try {
            req = new JsonParser().parse(frame.text()).getAsJsonObject();
        } catch (RuntimeException e) {
            LOG.warn("ws bad frame: user={} len={}", user.id, frame.text().length());
            reply(ctx, error(null, "消息格式错误"));
            return;
        }
        String type = str(req, "type");
        if (type == null) {
            LOG.warn("ws frame without type: user={}", user.id);
            reply(ctx, error(null, "缺少 type"));
            return;
        }
        if (!limiter.tryAcquire()) {
            LOG.warn("ws rate limited: user={} type={}", user.id, type);
            JsonObject err = error(type, "操作过于频繁,请稍后再试");
            err.addProperty("code", "rate_limited");
            copy(req, err, "convId");
            copy(req, err, "clientMsgId");
            copy(req, err, "seq");
            copy(req, err, "beforeSeq");
            copy(req, err, "requestId");
            reply(ctx, err);
            return;
        }
        long t0 = System.nanoTime();
        try {
            auth.verify(user.token);
            dispatch(ctx, type, req);
            if (!"ping".equals(type)) {
                LOG.debug("ws handled: user={} type={} conv={} cost={}ms", user.id, type, str(req, "convId"),
                        (System.nanoTime() - t0) / 1000000);
            }
        } catch (AuthException e) {
            reply(ctx, error("auth", e.getMessage()));
            ctx.close();
        } catch (BizException e) {
            LOG.warn("ws rejected: user={} type={} conv={} reason={}", user.id, type, str(req, "convId"),
                    e.getMessage());
            JsonObject err = error(type, e.getMessage());
            copy(req, err, "clientMsgId");
            copy(req, err, "convId");
            copy(req, err, "requestId");
            reply(ctx, err);
        } catch (Exception e) {
            LOG.error("ws failed: user={} type={} conv={}", user.id, type, str(req, "convId"), e);
            JsonObject err = error(type, "服务器繁忙,请稍后重试");
            copy(req, err, "convId");
            copy(req, err, "clientMsgId");
            copy(req, err, "requestId");
            reply(ctx, err);
        }
    }

    private void dispatch(ChannelHandlerContext ctx, String type, JsonObject req) {
        switch (type) {
            case "ping":
                onPing(ctx);
                break;
            case "send":
                onSend(ctx, req);
                break;
            case "read":
                onRead(req);
                break;
            case "history":
                onHistory(ctx, req, false);
                break;
            case "sync":
                onHistory(ctx, req, true);
                break;
            case "recall":
                onRecall(req);
                break;
            case "search":
                onSearch(ctx, req);
                break;
            case "open_single":
                onOpenSingle(ctx, req);
                break;
            case "create_group":
                onCreateGroup(ctx, req);
                break;
            case "users":
                onUsers(ctx);
                break;
            case "group_members":
                onGroupMembers(ctx, req);
                break;
            case "group_add":
                applyGroup(req, groups.add(user.id, lng(req, "convId"), ids(req, "userIds")));
                break;
            case "group_kick":
                applyGroup(req, groups.kick(user.id, lng(req, "convId"), lng(req, "userId")));
                break;
            case "group_quit":
                applyGroup(req, groups.quit(user.id, lng(req, "convId")));
                break;
            case "group_transfer":
                applyGroup(req, groups.transfer(user.id, lng(req, "convId"), lng(req, "userId")));
                break;
            case "group_rename":
                applyGroup(req, groups.rename(user.id, lng(req, "convId"), str(req, "name")));
                break;
            case "group_notice":
                applyGroup(req, groups.setNotice(user.id, lng(req, "convId"), str(req, "text")));
                break;
            case "notice_history":
                onNoticeHistory(ctx, req);
                break;
            case "conv_setting":
                onConvSetting(req);
                break;
            case "typing":
                onTyping(req);
                break;
            default:
                throw new BizException("未知指令: " + type);
        }
    }

    private void onPing(ChannelHandlerContext ctx) {
        reply(ctx, Json.obj("pong"));
    }

    private void sendInit(ChannelHandlerContext ctx) {
        JsonObject o = Json.obj("init");
        JsonObject me = new JsonObject();
        me.addProperty("id", user.id);
        me.addProperty("name", user.name);
        o.add("me", me);
        JsonArray convs = new JsonArray();
        for (ConvItem it : chat.listConvs(user.id)) {
            convs.add(Json.conv(it));
        }
        o.add("convs", convs);
        o.addProperty("serverTime", System.currentTimeMillis());
        reply(ctx, o);
    }

    private void onSend(ChannelHandlerContext ctx, JsonObject req) {
        long convId = lng(req, "convId");
        String cmid = str(req, "clientMsgId");
        SendResult r = msgs.send(user.id, convId, cmid, (int) lng(req, "msgType"), obj(req, "payload"),
                req.has("replyToSeq") ? Long.valueOf(lng(req, "replyToSeq")) : null, ids(req, "mentions"),
                req.has("atAll") && req.get("atAll").isJsonPrimitive() && req.get("atAll").getAsBoolean());
        JsonObject ack = Json.obj("ack");
        ack.addProperty("clientMsgId", cmid);
        ack.addProperty("convId", convId);
        ack.addProperty("seq", r.msg.seq);
        ack.addProperty("createdAt", r.msg.createdAt);
        reply(ctx, ack);
        LOG.info("msg sent: conv={} seq={} from={} type={} cmid={} dup={} members={}", convId, r.msg.seq, user.id,
                r.msg.type, cmid, r.duplicate, r.members.size());
        if (!r.duplicate) {
            JsonObject push = Json.obj("msg");
            push.add("msg", Json.msg(r.msg));
            sessions.push(r.members, push);
            if (r.senderReadAdvanced) {
                JsonObject rc = Json.obj("receipt");
                rc.addProperty("convId", convId);
                rc.addProperty("userId", user.id);
                rc.addProperty("seq", r.msg.seq);
                sessions.push(r.members, rc);
            }
        }
    }

    private void onRead(JsonObject req) {
        long convId = lng(req, "convId");
        ReadResult r = msgs.markRead(user.id, convId, lng(req, "seq"));
        LOG.debug("read: conv={} user={} reqSeq={} advancedTo={}", convId, user.id, lng(req, "seq"), r.seq);
        if (r.seq >= 0) {
            // 推给会话所有成员:对方据此更新"已读",自己的其他设备据此清除红点
            JsonObject o = Json.obj("receipt");
            o.addProperty("convId", convId);
            o.addProperty("userId", user.id);
            o.addProperty("seq", r.seq);
            sessions.push(r.members, o);
        }
    }

    private void onHistory(ChannelHandlerContext ctx, JsonObject req, boolean sync) {
        long convId = lng(req, "convId");
        HistoryResult h = sync ? msgs.sync(user.id, convId, lng(req, "afterSeq"))
                : msgs.history(user.id, convId, lng(req, "beforeSeq"), 30);
        JsonObject o = Json.obj(sync ? "sync" : "history");
        o.addProperty("convId", convId);
        JsonArray arr = new JsonArray();
        for (Msg m : h.msgs) {
            arr.add(Json.msg(m));
        }
        o.add("msgs", arr);
        if (!sync) {
            o.addProperty("beforeSeq", lng(req, "beforeSeq"));
        }
        JsonObject reads = new JsonObject();
        for (ReadState rs : h.reads) {
            reads.addProperty(String.valueOf(rs.userId), rs.lastReadSeq);
        }
        o.add("reads", reads);
        o.addProperty("hasMore", h.hasMore);
        reply(ctx, o);
    }

    private void onSearch(ChannelHandlerContext ctx, JsonObject req) {
        long t0 = System.currentTimeMillis();
        String kw = str(req, "keyword");
        long convId = lng(req, "convId");
        SearchResult r = msgs.search(user.id, kw, convId, lng(req, "beforeId"), 30);
        // 关键字属于用户输入内容,只记录长度
        LOG.info("search: user={} conv={} kwLen={} hits={} cost={}ms", user.id, convId,
                kw == null ? 0 : kw.length(), r.msgs.size(), System.currentTimeMillis() - t0);
        JsonObject o = Json.obj("search");
        o.addProperty("keyword", kw);
        o.addProperty("convId", convId);
        copy(req, o, "requestId");
        JsonArray arr = new JsonArray();
        for (Msg m : r.msgs) {
            JsonObject j = Json.msg(m);
            j.addProperty("id", m.id);
            arr.add(j);
        }
        o.add("msgs", arr);
        o.addProperty("hasMore", r.hasMore);
        reply(ctx, o);
    }

    private void onRecall(JsonObject req) {
        SendResult r = msgs.recall(user.id, lng(req, "convId"), lng(req, "seq"));
        LOG.info("msg recalled: conv={} seq={} by={}", r.msg.convId, r.msg.seq, user.id);
        JsonObject o = Json.obj("msg_op");
        o.addProperty("op", "recall");
        o.add("msg", Json.msg(r.msg));
        sessions.push(r.members, o);
    }

    private void onConvSetting(JsonObject req) {
        long convId = lng(req, "convId");
        Boolean muted = flag(req, "muted"), pinned = flag(req, "pinned");
        chat.updateSetting(user.id, convId, muted, pinned);
        LOG.info("conv setting: user={} conv={} muted={} pinned={}", user.id, convId, muted, pinned);
        JsonObject o = Json.obj("conv");
        o.add("conv", Json.conv(chat.convItem(convId, user.id)));
        sessions.push(user.id, o);
    }

    /** 输入中提示只转发给其他成员,不落库。 */
    private void onTyping(JsonObject req) {
        long convId = lng(req, "convId");
        List<Long> members = chat.memberIds(convId);
        if (!members.contains(user.id)) {
            return;
        }
        JsonObject o = Json.obj("typing");
        o.addProperty("convId", convId);
        o.addProperty("userId", user.id);
        o.addProperty("name", user.name);
        for (Long uid : members) {
            if (uid != user.id) {
                sessions.push(uid, o);
            }
        }
    }

    private static Boolean flag(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? Boolean.valueOf(e.getAsBoolean()) : null;
    }

    private void onOpenSingle(ChannelHandlerContext ctx, JsonObject req) {
        long convId = chat.openSingle(user.id, lng(req, "userId"));
        LOG.info("open single conv: conv={} user={} peer={}", convId, user.id, lng(req, "userId"));
        pushConv(convId, chat.memberIds(convId));
        JsonObject o = Json.obj("opened");
        o.addProperty("convId", convId);
        reply(ctx, o);
    }

    private void onCreateGroup(ChannelHandlerContext ctx, JsonObject req) {
        long convId = chat.createGroup(user.id, str(req, "name"), ids(req, "userIds"));
        LOG.info("group created: conv={} name={} by={} members={}", convId, str(req, "name"), user.id,
                ids(req, "userIds"));
        SendResult sys = msgs.sendSystem(convId, user.name + " 创建了群聊");
        pushConv(convId, sys.members);
        JsonObject push = Json.obj("msg");
        push.add("msg", Json.msg(sys.msg));
        sessions.push(sys.members, push);
        JsonObject o = Json.obj("opened");
        o.addProperty("convId", convId);
        reply(ctx, o);
    }

    private void onUsers(ChannelHandlerContext ctx) {
        JsonObject o = Json.obj("users");
        JsonArray arr = new JsonArray();
        for (ChatUser u : chat.listUsers()) {
            JsonObject j = new JsonObject();
            j.addProperty("id", u.id);
            j.addProperty("name", u.name);
            j.addProperty("online", sessions.isOnline(u.id));
            arr.add(j);
        }
        o.add("users", arr);
        reply(ctx, o);
    }

    private void onNoticeHistory(ChannelHandlerContext ctx, JsonObject req) {
        long convId = lng(req, "convId");
        JsonObject o = Json.obj("notice_history");
        o.addProperty("convId", convId);
        JsonArray arr = new JsonArray();
        for (demo.chat.model.NoticeView v : groups.noticeHistory(user.id, convId)) {
            JsonObject j = new JsonObject();
            j.addProperty("content", v.content);
            j.addProperty("author", v.authorName == null ? "" : v.authorName);
            j.addProperty("createdAt", v.createdAt);
            arr.add(j);
        }
        o.add("notices", arr);
        reply(ctx, o);
    }

    private void onGroupMembers(ChannelHandlerContext ctx, JsonObject req) {
        long convId = lng(req, "convId");
        JsonObject o = Json.obj("group_members");
        o.addProperty("convId", convId);
        JsonArray arr = new JsonArray();
        for (MemberView v : groups.members(user.id, convId)) {
            JsonObject j = new JsonObject();
            j.addProperty("userId", v.userId);
            j.addProperty("name", v.name);
            j.addProperty("role", v.role);
            j.addProperty("online", sessions.isOnline(v.userId));
            arr.add(j);
        }
        o.add("members", arr);
        reply(ctx, o);
    }

    /** 群变更落库后:写系统消息,通知被移出的人删除会话,向其余成员推送最新会话和系统消息。 */
    private void applyGroup(JsonObject req, Change ch) {
        long convId = lng(req, "convId");
        LOG.info("group op: type={} conv={} by={} target={} removed={}", str(req, "type"), convId, user.id,
                str(req, "userId"), ch.removed);
        SendResult sys = msgs.sendSystem(convId, ch.text);
        pushConv(convId, sys.members);
        JsonObject push = Json.obj("msg");
        push.add("msg", Json.msg(sys.msg));
        sessions.push(sys.members, push);
        for (Long uid : ch.removed) {
            JsonObject o = Json.obj("conv_removed");
            o.addProperty("convId", convId);
            sessions.push(uid, o);
        }
    }

    /** 把会话信息(按每个成员各自的已读游标)推给所有成员。 */
    private void pushConv(long convId, List<Long> members) {
        List<ReadState> states = members.isEmpty() ? java.util.Collections.<ReadState>emptyList()
                : msgs.readStates(members.get(0), convId);
        JsonObject reads = new JsonObject();
        for (ReadState rs : states) {
            reads.addProperty(String.valueOf(rs.userId), rs.lastReadSeq);
        }
        for (Long uid : members) {
            JsonObject o = Json.obj("conv");
            o.add("conv", Json.conv(chat.convItem(convId, uid)));
            o.add("reads", reads);
            sessions.push(uid, o);
        }
    }

    // ---------- 小工具 ----------
    private static void reply(ChannelHandlerContext ctx, JsonObject o) {
        Sessions.send(ctx.channel(), o.toString());
    }

    private static JsonObject error(String ref, String message) {
        JsonObject o = Json.obj("error");
        if (ref != null) {
            o.addProperty("ref", ref);
        }
        o.addProperty("message", message);
        return o;
    }

    private static void copy(JsonObject from, JsonObject to, String key) {
        JsonElement e = from.get(key);
        if (e != null && e.isJsonPrimitive()) {
            to.add(key, e);
        }
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static long lng(JsonObject o, String key) {
        JsonElement e = o.get(key);
        try {
            return e != null && e.isJsonPrimitive() ? e.getAsLong() : 0L;
        } catch (NumberFormatException ex) {
            throw new BizException("参数 " + key + " 不合法");
        }
    }

    private static JsonObject obj(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static List<Long> ids(JsonObject o, String key) {
        List<Long> out = new ArrayList<Long>();
        JsonElement e = o.get(key);
        if (e != null && e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) {
                try {
                    out.add(x.getAsLong());
                } catch (RuntimeException ex) {
                    throw new BizException("参数 " + key + " 不合法");
                }
            }
        }
        return out;
    }
}
