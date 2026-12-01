package demo.chat.msg;

/** 描述一种消息类型的通用行为,ChatService 据此处理,不需要知道具体类型。 */
public final class MessageTraits {
    public final boolean clientSendable;
    public final boolean countUnread;
    public final boolean recallable;

    public MessageTraits(boolean clientSendable, boolean countUnread, boolean recallable) {
        this.clientSendable = clientSendable;
        this.countUnread = countUnread;
        this.recallable = recallable;
    }
}
