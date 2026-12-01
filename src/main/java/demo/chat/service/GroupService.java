package demo.chat.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import demo.chat.dao.ChatMapper;
import demo.chat.dao.Db;
import demo.chat.model.ChatUser;
import demo.chat.model.Conv;
import demo.chat.model.Member;
import demo.chat.model.MemberView;
import demo.chat.model.NoticeView;

/**
 * 群管理:拉人、踢人、退群、转让、改名、公告。
 * 每个写操作在一个事务里完成校验和修改,返回系统消息文案和需要通知的人。
 */
public final class GroupService {
    public static final int MAX_MEMBERS = 200;
    public static final int MAX_NOTICE = 500;
    public static final int ROLE_OWNER = 2;

    /** 操作结果:text 是系统消息文案;removed 是被移出的用户(需要单独通知删除会话)。 */
    public static final class Change {
        public final String text;
        public final List<Long> removed;

        Change(String text, List<Long> removed) {
            this.text = text;
            this.removed = removed;
        }
    }

    private final Db db;

    public GroupService(Db db) {
        this.db = db;
    }

    public List<MemberView> members(long userId, long convId) {
        return db.read(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            requireMember(m, convId, userId);
            return m.listMembers(convId);
        });
    }

    public Change add(long userId, long convId, List<Long> userIds) {
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            Conv c = requireGroup(m, convId, userId);
            if (isLobby(c)) {
                throw new BizException("大厅无需拉人");
            }
            Set<Long> want = new LinkedHashSet<Long>(userIds);
            List<Long> existing = m.memberIds(convId);
            StringBuilder names = new StringBuilder();
            int added = 0;
            for (Long id : want) {
                if (existing.contains(id)) {
                    continue;
                }
                ChatUser u = m.findUser(id);
                if (u == null) {
                    throw new BizException("包含不存在的用户");
                }
                if (existing.size() + added >= MAX_MEMBERS) {
                    throw new BizException("群成员最多 " + MAX_MEMBERS + " 人");
                }
                Member mem = new Member();
                mem.convId = convId;
                mem.userId = id;
                mem.role = 0;
                // 新成员从加入时刻开始计未读,不把历史消息算作未读
                mem.lastReadSeq = m.maxSeq(convId);
                mem.joinedAt = System.currentTimeMillis();
                m.insertMember(mem);
                names.append(added == 0 ? "" : "、").append(u.name);
                added++;
            }
            if (added == 0) {
                throw new BizException("所选用户已在群中");
            }
            return new Change(nameOf(m, userId) + " 邀请 " + names + " 加入了群聊", Collections.<Long>emptyList());
        });
    }

    public Change kick(long userId, long convId, long target) {
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            Conv c = requireOwner(m, convId, userId);
            if (isLobby(c)) {
                throw new BizException("大厅不能移出成员");
            }
            if (target == userId) {
                throw new BizException("不能移出自己,请使用退出群聊");
            }
            requireMember(m, convId, target);
            String name = nameOf(m, target);
            m.deleteMember(convId, target);
            return new Change(name + " 已被移出群聊", Collections.singletonList(target));
        });
    }

    public Change quit(long userId, long convId) {
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            Conv c = requireGroup(m, convId, userId);
            if (isLobby(c)) {
                throw new BizException("大厅不能退出");
            }
            if (c.ownerId != null && c.ownerId == userId) {
                throw new BizException("群主需先转让群主身份才能退出");
            }
            String name = nameOf(m, userId);
            m.deleteMember(convId, userId);
            return new Change(name + " 退出了群聊", Collections.singletonList(userId));
        });
    }

    public Change transfer(long userId, long convId, long target) {
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            Conv c = requireOwner(m, convId, userId);
            if (isLobby(c)) {
                throw new BizException("大厅不能转让");
            }
            if (target == userId) {
                throw new BizException("你已经是群主");
            }
            requireMember(m, convId, target);
            m.updateMemberRole(convId, userId, 0);
            m.updateMemberRole(convId, target, ROLE_OWNER);
            m.updateConvOwner(convId, target);
            return new Change(nameOf(m, target) + " 成为新群主", Collections.<Long>emptyList());
        });
    }

    public Change rename(long userId, long convId, String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 30) {
            throw new BizException("群名称需为 1-30 个字");
        }
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            Conv c = requireOwner(m, convId, userId);
            if (isLobby(c)) {
                throw new BizException("大厅不能改名");
            }
            m.updateConvName(convId, n);
            return new Change(nameOf(m, userId) + " 将群名修改为「" + n + "」", Collections.<Long>emptyList());
        });
    }

    public Change setNotice(long userId, long convId, String text) {
        String t = text == null ? "" : text.trim();
        if (t.length() > MAX_NOTICE) {
            throw new BizException("公告最多 " + MAX_NOTICE + " 字");
        }
        return db.write(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            Conv c = requireOwner(m, convId, userId);
            if (isLobby(c)) {
                throw new BizException("大厅不能设置公告");
            }
            long now = System.currentTimeMillis();
            m.updateNotice(convId, t.isEmpty() ? null : t, now);
            if (!t.isEmpty()) {
                m.insertNotice(convId, userId, t, now);
            }
            String who = nameOf(m, userId);
            return new Change(t.isEmpty() ? who + " 清除了群公告" : who + " 发布了群公告",
                    Collections.<Long>emptyList());
        });
    }

    // ---------- 校验 ----------
    public List<NoticeView> noticeHistory(long userId, long convId) {
        return db.read(s -> {
            ChatMapper m = s.getMapper(ChatMapper.class);
            requireMember(m, convId, userId);
            return m.listNotices(convId, 50);
        });
    }

    private static boolean isLobby(Conv c) {
        return ChatService.LOBBY_KEY.equals(c.singleKey);
    }

    private static void requireMember(ChatMapper m, long convId, long userId) {
        if (m.findMember(convId, userId) == null) {
            throw new BizException("该用户不在群中");
        }
    }

    /** 会话存在、是群聊,且操作者是成员。 */
    private static Conv requireGroup(ChatMapper m, long convId, long userId) {
        Conv c = m.findConv(convId);
        if (c == null || c.type != Conv.GROUP) {
            throw new BizException("该会话不是群聊");
        }
        if (m.findMember(convId, userId) == null) {
            throw new BizException("你不在该群中");
        }
        return c;
    }

    private static Conv requireOwner(ChatMapper m, long convId, long userId) {
        Conv c = requireGroup(m, convId, userId);
        if (c.ownerId == null || c.ownerId != userId) {
            throw new BizException("只有群主可以执行该操作");
        }
        return c;
    }

    private static String nameOf(ChatMapper m, long userId) {
        ChatUser u = m.findUser(userId);
        return u == null ? "未知用户" : u.name;
    }
}
