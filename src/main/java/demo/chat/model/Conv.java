package demo.chat.model;

public class Conv {
    public static final int SINGLE = 1;
    public static final int GROUP = 2;

    public Long id;
    public Integer type;
    public String name;
    public String singleKey;
    public Long ownerId;
    public Long maxSeq;
    public Long lastMsgAt;
    public Long createdAt;
    public String notice;
    public Long noticeAt;
}
