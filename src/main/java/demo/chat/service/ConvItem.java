package demo.chat.service;

import demo.chat.model.ConvView;
import demo.chat.model.Msg;

/** 会话列表项:会话信息加最后一条消息。 */
public final class ConvItem {
    public final ConvView conv;
    public final Msg last;

    public ConvItem(ConvView conv, Msg last) {
        this.conv = conv;
        this.last = last;
    }
}
