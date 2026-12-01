package demo.chat.model;

public class Msg {
    public static final int NORMAL = 0;
    public static final int RECALLED = 1;

    public Long id;
    public Long convId;
    public Long seq;
    public Long senderId;
    public String senderName;
    public String clientMsgId;
    public Integer type;
    public String payload;
    public Integer payloadVer;
    public String summary;
    public Long replyToSeq;
    public Integer status;
    public Long createdAt;
}
