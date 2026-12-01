package demo.chat.model;

/** 会话列表的一行:会话信息加当前用户的已读游标。 */
public class ConvView {
    public Long id;
    public Integer type;
    public String name;
    public Long maxSeq;
    public Long lastMsgAt;
    public Long lastReadSeq;
    public Long lastAtSeq;
    public Integer muted;
    public Integer pinned;
    public Long settingsVersion;
    public Long peerId;
    public String peerName;
    public Long ownerId;
    public String singleKey;
    public String notice;
    public Long noticeAt;
}
