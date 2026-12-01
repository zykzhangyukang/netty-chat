package demo.chat;

import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import demo.chat.auth.AuthProvider;
import demo.chat.auth.LocalAuthProvider;
import demo.chat.auth.TokenStore;
import demo.chat.dao.Db;
import demo.chat.msg.MessageTypeRegistry;
import demo.chat.net.ChatChannelInitializer;
import demo.chat.net.Sessions;
import demo.chat.service.ChatService;
import demo.chat.service.GroupService;
import demo.chat.service.LocalFileStorage;
import demo.chat.service.MessageService;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import io.netty.util.concurrent.EventExecutorGroup;

public final class ChatServer {
    private static final Logger LOG = LoggerFactory.getLogger(ChatServer.class);

    public static void main(String[] args) throws Exception {
        AppConfig cfg = new AppConfig("chat.properties");
        int port = cfg.getInt("server.port", 8080);
        int maxUploadMb = cfg.getInt("upload.max-mb", 10);
        LOG.info("starting: port={} db={} fileDir={} maxUploadMb={} bizThreads={} authProvider={}", port,
                cfg.get("db.path", "./data/chat.db"), cfg.get("file.dir", "./data/files"), maxUploadMb,
                cfg.getInt("biz.threads", 16), cfg.get("auth.provider", "local"));

        Db db = new Db(cfg.get("db.path", "./data/chat.db"));
        TokenStore tokens = new TokenStore(db, TimeUnit.HOURS.toMillis(cfg.getInt("auth.token-ttl-hours", 12)));
        AuthProvider auth = createAuth(cfg, db, tokens);

        ChatService chat = new ChatService(db, new LocalFileStorage(cfg.get("file.dir", "./data/files")));
        MessageService msgs = new MessageService(db, MessageTypeRegistry.defaults(), chat);
        GroupService groups = new GroupService(db);
        Sessions sessions = new Sessions();

        EventLoopGroup boss = new NioEventLoopGroup(1);
        EventLoopGroup worker = new NioEventLoopGroup();
        // 业务线程池:认证、数据库、文件读写都在这里,不占用 IO 线程
        EventExecutorGroup biz = new DefaultEventExecutorGroup(cfg.getInt("biz.threads", 16));

        worker.scheduleAtFixedRate(tokens::sweep, 5, 5, TimeUnit.MINUTES);

        try {
            ServerBootstrap b = new ServerBootstrap();
            b.group(boss, worker)
                    .channel(NioServerSocketChannel.class)
                    .option(ChannelOption.SO_BACKLOG, 1024)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childHandler(new ChatChannelInitializer(biz, auth, chat, msgs, groups, sessions,
                            maxUploadMb * 1024 * 1024));
            Channel ch = b.bind(port).sync().channel();
            LOG.info("chat server started: http://localhost:{}/  (auth={})", port,
                    auth.getClass().getSimpleName());
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                LOG.info("shutting down");
                ch.close();
            }));
            ch.closeFuture().sync();
        } finally {
            boss.shutdownGracefully(0, 5, TimeUnit.SECONDS);
            worker.shutdownGracefully(0, 5, TimeUnit.SECONDS);
            biz.shutdownGracefully(0, 10, TimeUnit.SECONDS);
        }
    }

    /** 认证实现由配置选择。接入业务系统时在这里增加分支即可。 */
    private static AuthProvider createAuth(AppConfig cfg, Db db, TokenStore tokens) {
        String provider = cfg.get("auth.provider", "local");
        if ("local".equals(provider)) {
            return new LocalAuthProvider(db, tokens, Boolean.parseBoolean(cfg.get("auth.auto-register", "true")));
        }
        throw new IllegalArgumentException("unsupported auth.provider: " + provider);
    }
}
