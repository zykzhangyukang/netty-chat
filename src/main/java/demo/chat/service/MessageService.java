package demo.chat.service;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.google.gson.JsonObject;
import com.google.gson.JsonElement;

import demo.chat.dao.ChatMapper;
import demo.chat.dao.Db;
import demo.chat.model.Conv;
import demo.chat.model.Msg;
import demo.chat.model.ReadState;
import demo.chat.msg.MessageTypeHandler;
import demo.chat.msg.MessageTypeRegistry;
import demo.chat.msg.SendContext;
import demo.chat.msg.SystemHandler;
import demo.chat.msg.MergedHandler;

/** 消息收发、历史、已读游标、撤回。所有方法同步执行,调用方须在业务线程池里调用。 */
public final class MessageService {
    public static final long RECALL_WINDOW_MS = 2 * 60 * 1000L;
    private static final int MAX_PAGE = 50;
    private static final int MAX_SYNC = 200;
    private static final int MAX_MENTIONS = 50;

    public static final class SendResult {
        public final Msg msg;
        public final boolean duplicate;
        public final List<Long> members;
        /** 发送导致发送者的已读游标越过了对方未读消息,需要向会话成员推送一条已读回执。 */
        public boolean senderReadAdvanced;

        SendResult(Msg msg, boolean duplicate, List<Long> members) {
            this.msg = msg;
            this.duplicate = duplicate;
            this.members = members;
        }
    }

    public static final class ReadResult {
        /** 实际生效的已读位置;游标没有前进时为 -1。 */
        public final long seq;
        public final List<Long> members;

        ReadResult(long seq, List<Long> members) {
            this.seq = seq;
            this.members = members;
        }
    }

    public static final class HistoryResult {
        public final List<Msg> msgs;
        public final List<ReadState> reads;
        public final boolean hasMore;

        HistoryResult(List<Msg> msgs, List<ReadState> reads, boolean hasMore) {
            this.msgs = msgs;
            this.reads = reads;
            this.hasMore = hasMore;
        }
    }

    private final Db db;
    private final MessageTypeRegistry registry;
    private final ChatService chat;

    public MessageService(Db db, MessageTypeRegistry registry, ChatService chat) {
        this.db = db;
        this.registry = registry;
        this.chat = chat;
    }

    public SendResult send(long userId, long convId, String clientMsgId, int type, JsonObject payload,
                           Long replyToSeq, List<Long> mentions) {
        return send(userId, convId, clientMsgId, type, payload, replyToSeq, mentions, false);
    }

    /** atAll 表示 @所有人,仅群主可用。 */
    public SendResult send(long userId, long convId, String clientMsgId, int type, JsonObject payload,
                           Long replyToSeq, List<Long> mentions, boolean atAll) {
        if (clientMsgId == null || clientMsgId.isEmpty() || clientMsgId.length() > 64) {
            throw new BizException("clientMsgId 不合法");
        }
        final MessageTypeHandler h = registry.get(type);
        if (h == null || !h.traits().clientSendable) {
            throw new BizException("不支持的消息类型");
        }
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            if (m.findMember(convId, userId) == null) {
                throw new BizException("你不在该会话中");
            }
            Msg existing = m.findByClientMsgId(convId, userId, clientMsgId);
            if (existing != null) {
                return new SendResult(existing, true, m.memberIds(convId));
            }
            final JsonObject clean = h.validate(payload == null ? new JsonObject() : payload,
                    new SendContext(userId, convId, chat::fileMeta, chat::canReadFile,
                            (sourceConvId, seq) -> m.findMember(sourceConvId, userId) == null
                                    ? null : m.findMsg(sourceConvId, seq)));
            final String summary = h.summary(clean);
            if (atAll) {
                Conv c = m.findConv(convId);
                if (c == null || c.type != Conv.GROUP || c.ownerId == null || c.ownerId != userId) {
                    throw new BizException("只有群主可以 @所有人");
                }
            }
            return store(m, convId, userId, clientMsgId, h, clean, summary, replyToSeq, mentions, atAll);
        });
    }

    /** 服务端产生的系统消息(建群等)。 */
    public SendResult sendSystem(long convId, String text) {
        final MessageTypeHandler h = registry.get(SystemHandler.TYPE);
        JsonObject p = new JsonObject();
        p.addProperty("text", text);
        final JsonObject clean = h.validate(p, null);
        final String summary = h.summary(clean);
        return db.write(s -> store(s.getMapper(ChatMapper.class), convId, 0L, UUID.randomUUID().toString(), h,
                clean, summary, null, null, false));
    }

    private SendResult store(ChatMapper m, long convId, long senderId, String cmid, MessageTypeHandler h,
                             JsonObject clean, String summary, Long replyToSeq, List<Long> mentions,
                             boolean atAll) {
        List<Long> members = m.memberIds(convId);
        if (senderId != 0 && !members.contains(senderId)) {
            throw new BizException("你不在该会话中");
        }
        Msg dup = m.findByClientMsgId(convId, senderId, cmid);
        if (dup != null) {
            return new SendResult(dup, true, members);
        }
        if (replyToSeq != null && m.findMsg(convId, replyToSeq) == null) {
            throw new BizException("被引用的消息不存在");
        }
        long now = System.currentTimeMillis();
        // 被接受的 @ 对象:全员或显式列表(仅群成员,不含自己),写进 payload 供各端精确高亮
        List<Long> accepted = new java.util.ArrayList<Long>();
        if (atAll) {
            for (Long id : members) {
                if (id != senderId) {
                    accepted.add(id);
                }
            }
        } else if (mentions != null) {
            for (Long id : new LinkedHashSet<Long>(mentions)) {
                if (id != null && id != senderId && members.contains(id) && accepted.size() < MAX_MENTIONS) {
                    accepted.add(id);
                }
            }
        }
        if (!accepted.isEmpty() && h.type() == 1) {
            if (atAll) {
                clean.addProperty("atAll", true);
            } else {
                com.google.gson.JsonArray at = new com.google.gson.JsonArray();
                for (Long id : accepted) {
                    at.add(new com.google.gson.JsonPrimitive(id));
                }
                clean.add("at", at);
            }
        }
        m.bumpSeq(convId, now);
        long seq = m.maxSeq(convId);

        Msg msg = new Msg();
        msg.convId = convId;
        msg.seq = seq;
        msg.senderId = senderId;
        msg.clientMsgId = cmid;
        msg.type = h.type();
        msg.payload = clean.toString();
        msg.payloadVer = h.currentVersion();
        msg.summary = summary;
        msg.replyToSeq = replyToSeq;
        msg.createdAt = now;
        m.insertMsg(msg);
        if (msg.type == 2 || msg.type == 3 || msg.type == 5) {
            m.insertMessageFile(msg.id, clean.get("fileId").getAsString(), convId);
        } else if (msg.type == MergedHandler.TYPE) {
            for (JsonElement item : clean.getAsJsonArray("items")) {
                JsonObject it = item.getAsJsonObject();
                if (it.has("fileId")) {
                    m.insertMessageFile(msg.id, it.get("fileId").getAsString(), convId);
                }
            }
        }
        String searchText = h.searchText(clean);
        if (searchText != null && !searchText.isEmpty()) {
            m.insertFts(msg.id, searchText, convId);
        }

        boolean readJump = false;
        if (senderId != 0) {
            Long prev = m.readSeqOf(convId, senderId);
            readJump = prev != null && prev < seq - 1;
            m.advanceRead(convId, senderId, seq);
        }
        if (!h.traits().countUnread) {
            m.advanceCaughtUp(convId, seq);
        }
        for (Long id : accepted) {
            m.insertMention(convId, seq, id);
            m.updateAtSeq(convId, id, seq);
        }
        SendResult result = new SendResult(m.findMsg(convId, seq), false, members);
        result.senderReadAdvanced = readJump;
        return result;
    }

    public HistoryResult history(long userId, long convId, long beforeSeq, int limit) {
        final int n = Math.max(1, Math.min(limit, MAX_PAGE));
        final long before = beforeSeq <= 0 ? Long.MAX_VALUE : beforeSeq;
        return db.read(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            if (m.findMember(convId, userId) == null) {
                throw new BizException("你不在该会话中");
            }
            List<Msg> list = m.history(userId, convId, before, n + 1);
            boolean more = list.size() > n;
            if (more) {
                list = list.subList(0, n);
            }
            Collections.reverse(list);
            return new HistoryResult(list, m.readStates(userId, convId), more);
        });
    }

    /** 断线重连后补发:返回 seq 大于 afterSeq 的消息,正序。 */
    public HistoryResult sync(long userId, long convId, long afterSeq) {
        return db.read(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            if (m.findMember(convId, userId) == null) {
                throw new BizException("你不在该会话中");
            }
            List<Msg> list = m.after(userId, convId, Math.max(0, afterSeq), MAX_SYNC + 1);
            boolean more = list.size() > MAX_SYNC;
            if (more) {
                list = list.subList(0, MAX_SYNC);
            }
            return new HistoryResult(list, m.readStates(userId, convId), more);
        });
    }

    public List<ReadState> readStates(long userId, long convId) {
        return db.read(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            if (m.findMember(convId, userId) == null) {
                throw new BizException("你不在该会话中");
            }
            return m.readStates(userId, convId);
        });
    }

    public ReadResult markRead(long userId, long convId, long seq) {
        requireMember(userId, convId);
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            long eff = Math.min(seq, m.maxSeq(convId));
            if (eff <= 0 || m.advanceRead(convId, userId, eff) == 0) {
                return new ReadResult(-1, Collections.<Long>emptyList());
            }
            return new ReadResult(eff, m.memberIds(convId));
        });
    }

    public SendResult recall(long userId, long convId, long seq) {
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            if (m.findMember(convId, userId) == null) {
                throw new BizException("你不在该会话中");
            }
            Msg msg = m.findMsg(convId, seq);
            MessageTypeHandler h = msg == null ? null : registry.get(msg.type);
            if (msg == null || h == null || !h.traits().recallable || msg.senderId != userId) {
                throw new BizException("该消息无法撤回");
            }
            long notBefore = System.currentTimeMillis() - RECALL_WINDOW_MS;
            if (m.recall(convId, seq, userId, notBefore) == 0) {
                throw new BizException("只能撤回 2 分钟内发送的消息");
            }
            return new SendResult(m.findMsg(convId, seq), false, m.memberIds(convId));
        });
    }

    public static final class SearchResult {
        public final List<Msg> msgs;
        public final boolean hasMore;

        SearchResult(List<Msg> msgs, boolean hasMore) {
            this.msgs = msgs;
            this.hasMore = hasMore;
        }
    }

    /** 搜索聊天记录。convId 为 0 搜索全部会话;beforeId 为 0 从最新开始,否则取 id 更小的下一页。 */
    public SearchResult search(long userId, String keyword, long convId, long beforeId, int limit) {
        final String kw = keyword == null ? "" : keyword.trim();
        final int len = kw.codePointCount(0, kw.length());
        if (len == 0 || len > 50) {
            throw new BizException("搜索关键字需为 1-50 个字符");
        }
        if (convId != 0) {
            requireMember(userId, convId);
        }
        final int n = Math.max(1, Math.min(limit, MAX_PAGE));
        final long before = beforeId <= 0 ? Long.MAX_VALUE : beforeId;
        return db.read(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            List<Msg> list;
            if (len >= 3) {
                // 作为短语匹配,双引号转义后整体加引号,避免 FTS 查询语法被注入
                list = m.searchFts(userId, "\"" + kw.replace("\"", "\"\"") + "\"", convId, before, n + 1);
            } else {
                String esc = kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                list = m.searchLike(userId, "%" + esc + "%", convId, before, n + 1);
            }
            boolean more = list.size() > n;
            return new SearchResult(more ? list.subList(0, n) : list, more);
        });
    }

    private void requireMember(long userId, long convId) {
        if (db.read(s -> s.getMapper(ChatMapper.class).findMember(convId, userId)) == null) {
            throw new BizException("你不在该会话中");
        }
    }
}
