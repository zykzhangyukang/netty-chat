package demo.chat.dao;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.SelectKey;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import demo.chat.model.ChatUser;
import demo.chat.model.Conv;
import demo.chat.model.ConvView;
import demo.chat.model.FileMeta;
import demo.chat.model.Member;
import demo.chat.model.MemberView;
import demo.chat.model.Msg;
import demo.chat.model.NoticeView;
import demo.chat.model.ReadState;

public interface ChatMapper {

    // ---------- 用户 ----------
    @Select("SELECT * FROM chat_user WHERE external_id = #{ext}")
    ChatUser findUserByExternal(@Param("ext") String ext);

    @Select("SELECT * FROM chat_user WHERE id = #{id}")
    ChatUser findUser(@Param("id") long id);

    @Select("SELECT * FROM chat_user WHERE name = #{name} ORDER BY id LIMIT 1")
    ChatUser findUserByName(@Param("name") String name);

    @Select("SELECT * FROM chat_user ORDER BY name LIMIT 500")
    List<ChatUser> listUsers();

    @Insert("INSERT INTO chat_user(external_id, name, avatar, created_at) "
            + "VALUES(#{externalId}, #{name}, #{avatar}, #{createdAt})")
    @SelectKey(statement = "SELECT last_insert_rowid()", keyProperty = "id", before = false, resultType = long.class)
    int insertUser(ChatUser u);

    @Update("UPDATE chat_user SET name = #{name}, avatar = #{avatar} WHERE id = #{id}")
    int updateUserProfile(@Param("id") long id, @Param("name") String name, @Param("avatar") String avatar);

    // ---------- 会话 ----------
    @Select("SELECT * FROM conv WHERE id = #{id}")
    Conv findConv(@Param("id") long id);

    @Select("SELECT * FROM conv WHERE single_key = #{key}")
    Conv findConvByKey(@Param("key") String key);

    @Insert("INSERT INTO conv(type, name, single_key, owner_id, max_seq, last_msg_at, created_at) "
            + "VALUES(#{type}, #{name}, #{singleKey}, #{ownerId}, 0, #{createdAt}, #{createdAt})")
    @SelectKey(statement = "SELECT last_insert_rowid()", keyProperty = "id", before = false, resultType = long.class)
    int insertConv(Conv c);

    @Insert("INSERT OR IGNORE INTO conv_member(conv_id, user_id, role, last_read_seq, last_at_seq, muted, joined_at) "
            + "VALUES(#{convId}, #{userId}, #{role}, #{lastReadSeq}, 0, 0, #{joinedAt})")
    int insertMember(Member m);

    @Select("SELECT * FROM conv_member WHERE conv_id = #{convId} AND user_id = #{userId}")
    Member findMember(@Param("convId") long convId, @Param("userId") long userId);

    @Select("SELECT user_id FROM conv_member WHERE conv_id = #{convId}")
    List<Long> memberIds(@Param("convId") long convId);

    // ---------- 群管理 ----------
    @Select("SELECT m.user_id, u.name, m.role FROM conv_member m JOIN chat_user u ON u.id = m.user_id "
            + "WHERE m.conv_id = #{convId} ORDER BY m.role DESC, m.joined_at, m.user_id")
    List<MemberView> listMembers(@Param("convId") long convId);

    @org.apache.ibatis.annotations.Delete("DELETE FROM conv_member WHERE conv_id = #{convId} AND user_id = #{userId}")
    int deleteMember(@Param("convId") long convId, @Param("userId") long userId);

    @Update("UPDATE conv SET name = #{name} WHERE id = #{id}")
    int updateConvName(@Param("id") long id, @Param("name") String name);

    @Update("UPDATE conv SET owner_id = #{ownerId} WHERE id = #{id}")
    int updateConvOwner(@Param("id") long id, @Param("ownerId") long ownerId);

    @Update("UPDATE conv_member SET role = #{role} WHERE conv_id = #{convId} AND user_id = #{userId}")
    int updateMemberRole(@Param("convId") long convId, @Param("userId") long userId, @Param("role") int role);

    @Update("UPDATE conv SET notice = #{notice}, notice_at = #{at} WHERE id = #{id}")
    int updateNotice(@Param("id") long id, @Param("notice") String notice, @Param("at") long at);

    String CONV_VIEW_SQL =
            "SELECT c.id, c.type, c.max_seq, c.last_msg_at, m.last_read_seq, m.last_at_seq, "
            + "m.muted, m.pinned, m.settings_version, "
            + "c.owner_id, c.single_key, c.notice, c.notice_at, "
            + "CASE WHEN c.type = 1 THEN pu.name ELSE c.name END AS name, "
            + "pm.user_id AS peer_id, pu.name AS peer_name "
            + "FROM conv_member m JOIN conv c ON c.id = m.conv_id "
            + "LEFT JOIN conv_member pm ON c.type = 1 AND pm.conv_id = c.id AND pm.user_id <> m.user_id "
            + "LEFT JOIN chat_user pu ON pu.id = pm.user_id ";

    @Select(CONV_VIEW_SQL + "WHERE m.user_id = #{userId} ORDER BY c.last_msg_at DESC, c.id")
    List<ConvView> listConvs(@Param("userId") long userId);

    @Select(CONV_VIEW_SQL + "WHERE m.user_id = #{userId} AND c.id = #{convId}")
    ConvView getConvView(@Param("convId") long convId, @Param("userId") long userId);

    // ---------- 消息 ----------
    @Update("UPDATE conv_member SET muted = #{v}, settings_version = settings_version + 1 "
            + "WHERE conv_id = #{convId} AND user_id = #{userId}")
    int setMuted(@Param("convId") long convId, @Param("userId") long userId, @Param("v") int v);

    @Update("UPDATE conv_member SET pinned = #{v}, settings_version = settings_version + 1 "
            + "WHERE conv_id = #{convId} AND user_id = #{userId}")
    int setPinned(@Param("convId") long convId, @Param("userId") long userId, @Param("v") int v);

    @Update("UPDATE conv SET max_seq = max_seq + 1, last_msg_at = #{now} WHERE id = #{convId}")
    int bumpSeq(@Param("convId") long convId, @Param("now") long now);

    @Select("SELECT max_seq FROM conv WHERE id = #{convId}")
    long maxSeq(@Param("convId") long convId);

    String MSG_SQL = "SELECT m.*, u.name AS sender_name FROM message m "
            + "LEFT JOIN chat_user u ON u.id = m.sender_id ";

    @Select(MSG_SQL + "WHERE m.conv_id = #{convId} AND m.sender_id = #{senderId} AND m.client_msg_id = #{cmid}")
    Msg findByClientMsgId(@Param("convId") long convId, @Param("senderId") long senderId,
                          @Param("cmid") String cmid);

    @Select(MSG_SQL + "WHERE m.conv_id = #{convId} AND m.seq = #{seq}")
    Msg findMsg(@Param("convId") long convId, @Param("seq") long seq);

    @Insert("INSERT INTO message(conv_id, seq, sender_id, client_msg_id, type, payload, payload_ver, summary, "
            + "reply_to_seq, status, created_at) VALUES(#{convId}, #{seq}, #{senderId}, #{clientMsgId}, #{type}, "
            + "#{payload}, #{payloadVer}, #{summary}, #{replyToSeq}, 0, #{createdAt})")
    @SelectKey(statement = "SELECT last_insert_rowid()", keyProperty = "id", before = false, resultType = long.class)
    int insertMsg(Msg m);

    @Insert("INSERT OR IGNORE INTO message_file(message_id, file_id, conv_id) "
            + "VALUES(#{messageId}, #{fileId}, #{convId})")
    int insertMessageFile(@Param("messageId") long messageId, @Param("fileId") String fileId,
                          @Param("convId") long convId);

    @Insert("INSERT INTO message_fts(rowid, text, conv_id) VALUES(#{id}, #{text}, #{convId})")
    int insertFts(@Param("id") long id, @Param("text") String text, @Param("convId") long convId);

    /** 关键字不少于 3 个字符:走 FTS5 trigram 索引。convId 为 0 表示搜索全部会话。 */
    @Select(MSG_SQL + "JOIN message_fts f ON f.rowid = m.id "
            + "JOIN conv_member cm ON cm.conv_id = m.conv_id AND cm.user_id = #{userId} "
            + "WHERE f.text MATCH #{q} AND m.status = 0 AND (#{convId} = 0 OR m.conv_id = #{convId}) "
            + "AND m.id < #{beforeId} ORDER BY m.id DESC LIMIT #{limit}")
    List<Msg> searchFts(@Param("userId") long userId, @Param("q") String q, @Param("convId") long convId,
                        @Param("beforeId") long beforeId, @Param("limit") int limit);

    /** 关键字过短,trigram 无法匹配,退化为 LIKE。只扫描当前用户所在会话的索引行。 */
    @Select(MSG_SQL + "JOIN message_fts f ON f.rowid = m.id "
            + "JOIN conv_member cm ON cm.conv_id = m.conv_id AND cm.user_id = #{userId} "
            + "WHERE f.text LIKE #{q} ESCAPE '\\' AND m.status = 0 AND (#{convId} = 0 OR m.conv_id = #{convId}) "
            + "AND m.id < #{beforeId} ORDER BY m.id DESC LIMIT #{limit}")
    List<Msg> searchLike(@Param("userId") long userId, @Param("q") String q, @Param("convId") long convId,
                         @Param("beforeId") long beforeId, @Param("limit") int limit);

    /** 向前翻页:seq 小于 beforeSeq 的最近 limit 条,按 seq 倒序返回。 */
    @Select(MSG_SQL + "JOIN conv_member viewer ON viewer.conv_id = m.conv_id AND viewer.user_id = #{userId} "
            + "WHERE m.conv_id = #{convId} AND m.seq < #{beforeSeq} ORDER BY m.seq DESC LIMIT #{limit}")
    List<Msg> history(@Param("userId") long userId, @Param("convId") long convId, @Param("beforeSeq") long beforeSeq,
                      @Param("limit") int limit);

    /** 断线补发:seq 大于 afterSeq 的消息,按 seq 正序返回。 */
    @Select(MSG_SQL + "JOIN conv_member viewer ON viewer.conv_id = m.conv_id AND viewer.user_id = #{userId} "
            + "WHERE m.conv_id = #{convId} AND m.seq > #{afterSeq} ORDER BY m.seq ASC LIMIT #{limit}")
    List<Msg> after(@Param("userId") long userId, @Param("convId") long convId, @Param("afterSeq") long afterSeq,
                    @Param("limit") int limit);

    @Update("UPDATE message SET status = 1 WHERE conv_id = #{convId} AND seq = #{seq} "
            + "AND sender_id = #{senderId} AND status = 0 AND created_at >= #{notBefore}")
    int recall(@Param("convId") long convId, @Param("seq") long seq, @Param("senderId") long senderId,
               @Param("notBefore") long notBefore);

    @Insert("INSERT OR IGNORE INTO message_mention(conv_id, seq, user_id) VALUES(#{convId}, #{seq}, #{userId})")
    int insertMention(@Param("convId") long convId, @Param("seq") long seq, @Param("userId") long userId);

    @Update("UPDATE conv_member SET last_at_seq = #{seq} WHERE conv_id = #{convId} AND user_id = #{userId} "
            + "AND last_at_seq < #{seq}")
    int updateAtSeq(@Param("convId") long convId, @Param("userId") long userId, @Param("seq") long seq);

    // ---------- 已读 ----------
    /** 游标只增不减,乱序上报不会回退。 */
    @Update("UPDATE conv_member SET last_read_seq = #{seq} WHERE conv_id = #{convId} AND user_id = #{userId} "
            + "AND last_read_seq < #{seq}")
    int advanceRead(@Param("convId") long convId, @Param("userId") long userId, @Param("seq") long seq);

    @Select("SELECT members.user_id, members.last_read_seq FROM conv_member members "
            + "JOIN conv_member viewer ON viewer.conv_id = members.conv_id AND viewer.user_id = #{userId} "
            + "WHERE members.conv_id = #{convId}")
    List<ReadState> readStates(@Param("userId") long userId, @Param("convId") long convId);

    // ---------- 文件 ----------
    @Insert("INSERT INTO file_meta(id, owner_id, name, size, mime, path, created_at) "
            + "VALUES(#{id}, #{ownerId}, #{name}, #{size}, #{mime}, #{path}, #{createdAt})")
    int insertFile(FileMeta f);

    @Select("SELECT * FROM file_meta WHERE id = #{id}")
    FileMeta findFile(@Param("id") String id);

    /** 仅已发送且未撤回的结构化引用能授权下载。 */
    @Select("SELECT COUNT(*) FROM message_file f "
            + "JOIN conv_member cm ON cm.conv_id = f.conv_id AND cm.user_id = #{userId} "
            + "JOIN message m ON m.id = f.message_id AND m.status = 0 "
            + "WHERE f.file_id = #{fileId}")
    int countFileAccess(@Param("userId") long userId, @Param("fileId") String fileId);

    @Select("SELECT last_read_seq FROM conv_member WHERE conv_id = #{convId} AND user_id = #{userId}")
    Long readSeqOf(@Param("convId") long convId, @Param("userId") long userId);

    /** 不计未读的消息(如系统消息)写入后,把已追平到上一条的成员游标一起推进。 */
    @Update("UPDATE conv_member SET last_read_seq = #{seq} WHERE conv_id = #{convId} AND last_read_seq = #{seq} - 1")
    int advanceCaughtUp(@Param("convId") long convId, @Param("seq") long seq);

    @Insert("INSERT INTO conv_notice(conv_id, author_id, content, created_at) "
            + "VALUES(#{convId}, #{authorId}, #{content}, #{at})")
    int insertNotice(@Param("convId") long convId, @Param("authorId") long authorId,
            @Param("content") String content, @Param("at") long at);

    /** 群公告历史,最新的在前。 */
    @Select("SELECT n.id, n.content, n.created_at, u.name AS author_name FROM conv_notice n "
            + "LEFT JOIN chat_user u ON u.id = n.author_id WHERE n.conv_id = #{convId} "
            + "ORDER BY n.id DESC LIMIT #{limit}")
    List<NoticeView> listNotices(@Param("convId") long convId, @Param("limit") int limit);
}
