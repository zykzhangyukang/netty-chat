package demo.chat.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import demo.chat.auth.Principal;
import demo.chat.dao.ChatMapper;
import demo.chat.dao.Db;
import demo.chat.model.ChatUser;
import demo.chat.model.Conv;
import demo.chat.model.ConvView;
import demo.chat.model.FileMeta;
import demo.chat.model.Member;

/** 用户开通、会话管理、文件元数据。消息收发见 MessageService。 */
public final class ChatService {
    public static final String LOBBY_KEY = "lobby";
    private static final int MAX_GROUP_MEMBERS = 200;

    private final Db db;
    private final FileStorage storage;
    private volatile long lobbyId;

    public ChatService(Db db, FileStorage storage) {
        this.db = db;
        this.storage = storage;
        this.lobbyId = ensureLobby();
    }

    private long ensureLobby() {
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            Conv c = m.findConvByKey(LOBBY_KEY);
            if (c == null) {
                c = new Conv();
                c.type = Conv.GROUP;
                c.name = "大厅";
                c.singleKey = LOBBY_KEY;
                c.createdAt = System.currentTimeMillis();
                m.insertConv(c);
            }
            return c.id;
        });
    }

    /** 首次认证通过时开通聊天用户并加入大厅;之后同步昵称和头像。 */
    public ChatUser provision(Principal p) {
        ChatUser u = db.read(s -> s.getMapper(ChatMapper.class).findUserByExternal(p.externalId));
        if (u != null && eq(u.name, p.name) && eq(u.avatar, p.avatar)) {
            return u;
        }
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            ChatUser x = m.findUserByExternal(p.externalId);
            if (x == null) {
                x = new ChatUser();
                x.externalId = p.externalId;
                x.name = p.name;
                x.avatar = p.avatar;
                x.createdAt = System.currentTimeMillis();
                m.insertUser(x);
                m.insertMember(newMember(lobbyId, x.id));
            } else {
                m.updateUserProfile(x.id, p.name, p.avatar);
                x.name = p.name;
                x.avatar = p.avatar;
            }
            return x;
        });
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static Member newMember(long convId, long userId) {
        Member m = new Member();
        m.convId = convId;
        m.userId = userId;
        m.role = 0;
        m.lastReadSeq = 0L;
        m.joinedAt = System.currentTimeMillis();
        return m;
    }

    public List<ChatUser> listUsers() {
        return db.read(s -> s.getMapper(ChatMapper.class).listUsers());
    }

    public ChatUser findUser(long id) {
        return db.read(s -> s.getMapper(ChatMapper.class).findUser(id));
    }

    // ---------- 会话 ----------
    public List<ConvItem> listConvs(long userId) {
        return db.read(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            List<ConvItem> out = new ArrayList<ConvItem>();
            for (ConvView v : m.listConvs(userId)) {
                out.add(new ConvItem(v, v.maxSeq > 0 ? m.findMsg(v.id, v.maxSeq) : null));
            }
            return out;
        });
    }

    public ConvItem convItem(long convId, long userId) {
        return db.read(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            ConvView v = m.getConvView(convId, userId);
            if (v == null) {
                throw new BizException("你不在该会话中");
            }
            return new ConvItem(v, v.maxSeq > 0 ? m.findMsg(v.id, v.maxSeq) : null);
        });
    }

    public List<Long> memberIds(long convId) {
        return db.read(s -> s.getMapper(ChatMapper.class).memberIds(convId));
    }

    /** 当前用户对会话的个人设置:免打扰、置顶。传 null 表示不修改。 */
    public void updateSetting(long userId, long convId, Boolean muted, Boolean pinned) {
        int n = db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            if (m.findMember(convId, userId) == null) {
                return 0;
            }
            if (muted != null) {
                m.setMuted(convId, userId, muted ? 1 : 0);
            }
            if (pinned != null) {
                m.setPinned(convId, userId, pinned ? 1 : 0);
            }
            return 1;
        });
        if (n == 0) {
            throw new BizException("你不在该会话中");
        }
    }

    /** 打开(必要时创建)与对方的单聊,返回会话 ID。 */
    public long openSingle(long userId, long peerId) {
        if (userId == peerId) {
            throw new BizException("不能和自己单聊");
        }
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            if (m.findUser(peerId) == null) {
                throw new BizException("用户不存在");
            }
            String key = Math.min(userId, peerId) + "_" + Math.max(userId, peerId);
            Conv c = m.findConvByKey(key);
            if (c == null) {
                c = new Conv();
                c.type = Conv.SINGLE;
                c.singleKey = key;
                c.createdAt = System.currentTimeMillis();
                m.insertConv(c);
                m.insertMember(newMember(c.id, userId));
                m.insertMember(newMember(c.id, peerId));
            }
            return c.id;
        });
    }

    /** 创建群聊,创建者为群主。 */
    public long createGroup(long userId, String name, List<Long> memberIds) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 30) {
            throw new BizException("群名称需为 1-30 个字");
        }
        Set<Long> ids = new LinkedHashSet<Long>();
        ids.add(userId);
        if (memberIds != null) {
            ids.addAll(memberIds);
        }
        if (ids.size() < 2) {
            throw new BizException("请至少选择一位成员");
        }
        if (ids.size() > MAX_GROUP_MEMBERS) {
            throw new BizException("群成员最多 " + MAX_GROUP_MEMBERS + " 人");
        }
        final String groupName = n;
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            for (Long id : ids) {
                if (m.findUser(id) == null) {
                    throw new BizException("包含不存在的用户");
                }
            }
            Conv c = new Conv();
            c.type = Conv.GROUP;
            c.name = groupName;
            c.ownerId = userId;
            c.createdAt = System.currentTimeMillis();
            m.insertConv(c);
            for (Long id : ids) {
                Member mem = newMember(c.id, id);
                mem.role = id == userId ? 2 : 0;
                m.insertMember(mem);
            }
            return c.id;
        });
    }

    // ---------- 文件 ----------
    public FileMeta saveFile(long ownerId, String name, String mime, byte[] data) {
        FileMeta f = new FileMeta();
        f.id = UUID.randomUUID().toString();
        f.ownerId = ownerId;
        f.name = name;
        f.size = (long) data.length;
        f.mime = mime;
        f.path = f.id;
        f.createdAt = System.currentTimeMillis();
        try {
            storage.save(f.path, data);
        } catch (java.io.IOException e) {
            throw new BizException("文件保存失败");
        }
        db.write(s -> s.getMapper(ChatMapper.class).insertFile(f));
        return f;
    }

    public FileMeta fileMeta(String id) {
        return db.read(s -> s.getMapper(ChatMapper.class).findFile(id));
    }

    public byte[] fileBytes(FileMeta f) {
        try {
            return storage.load(f.path);
        } catch (java.io.IOException e) {
            throw new BizException("文件不存在");
        }
    }

    /** 文件下载权限:上传者本人,或所在会话中有消息引用了该文件的成员。 */
    public boolean canReadFile(long userId, FileMeta f) {
        if (f == null) {
            return false;
        }
        if (f.ownerId == userId) {
            return true;
        }
        return db.read(s -> s.getMapper(ChatMapper.class).countFileAccess(userId, f.id)) > 0;
    }
}
