package demo.chat.net;

import java.util.HashMap;
import java.util.Map;

import demo.chat.auth.AuthProvider;
import demo.chat.service.ChatService;
import demo.chat.service.GroupService;
import demo.chat.service.MessageService;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.EventExecutorGroup;

public final class ChatChannelInitializer extends ChannelInitializer<SocketChannel> {
    private static final int MAX_WS_FRAME = 512 * 1024;

    private final EventExecutorGroup biz;
    private final AuthProvider auth;
    private final ChatService chat;
    private final MessageService msgs;
    private final GroupService groups;
    private final Sessions sessions;
    private final int maxHttpBody;
    private final Map<String, byte[]> assets = new HashMap<String, byte[]>();

    public ChatChannelInitializer(EventExecutorGroup biz, AuthProvider auth, ChatService chat,
                                  MessageService msgs, GroupService groups, Sessions sessions, int maxHttpBody) {
        this.biz = biz;
        this.auth = auth;
        this.chat = chat;
        this.msgs = msgs;
        this.groups = groups;
        this.sessions = sessions;
        this.maxHttpBody = maxHttpBody;
        for (String name : new String[] {"/index.html", "/app.css", "/app.js"}) {
            assets.put(name, HttpHandler.loadResource("/static" + name));
        }
    }

    @Override
    protected void initChannel(SocketChannel ch) {
        ch.pipeline()
                .addLast(new HttpServerCodec())
                .addLast(new HttpObjectAggregator(maxHttpBody + 8192))
                .addLast(new IdleStateHandler(90, 0, 0))
                .addLast(biz, new HttpHandler(auth, chat, sessions, assets))
                .addLast(new WebSocketServerProtocolHandler("/ws", null, false, MAX_WS_FRAME))
                .addLast(biz, new WsHandler(chat, msgs, groups, auth, sessions));
    }
}
