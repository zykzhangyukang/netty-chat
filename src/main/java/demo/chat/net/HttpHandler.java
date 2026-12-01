package demo.chat.net;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import demo.chat.auth.AuthException;
import demo.chat.auth.AuthProvider;
import demo.chat.auth.LoginResult;
import demo.chat.auth.Principal;
import demo.chat.model.ChatUser;
import demo.chat.model.FileMeta;
import demo.chat.service.BizException;
import demo.chat.service.ChatService;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;

/** HTTP 接口:静态页面、登录登出、文件上传下载,以及 WebSocket 升级前的认证。运行在业务线程池上。 */
final class HttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
    private static final Logger LOG = LoggerFactory.getLogger(HttpHandler.class);
    private static final Set<String> IMAGE_MIME = new HashSet<String>(
            Arrays.asList("image/png", "image/jpeg", "image/gif", "image/webp"));
    private static final Set<String> AUDIO_MIME = new HashSet<String>(
            Arrays.asList("audio/webm", "audio/ogg", "audio/mp4", "audio/mpeg", "audio/wav"));
    private static final String CSP = "default-src 'self'; img-src 'self' data: blob:; "
            + "style-src 'self' 'unsafe-inline'; script-src 'self'; "
            + "connect-src 'self' ws: wss:; frame-ancestors 'none'";

    /** 登录限流:每个来源 IP 每分钟最多 10 次,多个连接共享。 */
    private static final Map<String, RateLimiter> LOGIN_LIMITS = new ConcurrentHashMap<String, RateLimiter>();

    private final AuthProvider auth;
    private final ChatService chat;
    private final Sessions sessions;
    private final Map<String, byte[]> assets;

    HttpHandler(AuthProvider auth, ChatService chat, Sessions sessions, Map<String, byte[]> assets) {
        this.auth = auth;
        this.chat = chat;
        this.sessions = sessions;
        this.assets = assets;
    }

    static byte[] loadResource(String path) {
        try (InputStream in = HttpHandler.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + path);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest req) {
        QueryStringDecoder qs = new QueryStringDecoder(req.uri());
        String path = qs.path();
        try {
            if ("/ws".equals(path) && req.headers().contains(HttpHeaderNames.UPGRADE)) {
                handshake(ctx, req, qs);
                return;
            }
            route(ctx, req, qs, path);
        } catch (AuthException e) {
            LOG.warn("http {} {} unauthorized: ip={} reason={}", req.method(), path, clientIp(ctx), e.getMessage());
            json(ctx, req, HttpResponseStatus.UNAUTHORIZED, errorBody(e.getMessage()));
        } catch (BizException e) {
            LOG.warn("http {} {} rejected: ip={} reason={}", req.method(), path, clientIp(ctx), e.getMessage());
            json(ctx, req, HttpResponseStatus.BAD_REQUEST, errorBody(e.getMessage()));
        } catch (Exception e) {
            LOG.error("http {} {} failed: ip={}", req.method(), path, clientIp(ctx), e);
            json(ctx, req, HttpResponseStatus.INTERNAL_SERVER_ERROR, errorBody("服务器繁忙,请稍后重试"));
        }
    }

    private void route(ChannelHandlerContext ctx, FullHttpRequest req, QueryStringDecoder qs, String path)
            throws Exception {
        HttpMethod m = req.method();
        byte[] asset = m == HttpMethod.GET ? assets.get("/".equals(path) ? "/index.html" : path) : null;
        if (asset != null) {
            respond(ctx, req, HttpResponseStatus.OK, contentType(path), asset, null);
        } else if (m == HttpMethod.GET && "/api/health".equals(path)) {
            JsonObject o = new JsonObject();
            o.addProperty("status", "ok");
            o.addProperty("connections", sessions.connectionCount());
            json(ctx, req, HttpResponseStatus.OK, o.toString());
        } else if (m == HttpMethod.POST && "/api/login".equals(path)) {
            login(ctx, req);
        } else if (m == HttpMethod.POST && "/api/logout".equals(path)) {
            String token = bearer(req, qs);
            auth.logout(token);
            sessions.revokeToken(token);
            json(ctx, req, HttpResponseStatus.OK, "{}");
        } else if (m == HttpMethod.POST && "/api/files".equals(path)) {
            upload(ctx, req, qs);
        } else if (m == HttpMethod.GET && path.startsWith("/api/files/")) {
            download(ctx, req, qs, path.substring("/api/files/".length()));
        } else {
            json(ctx, req, HttpResponseStatus.NOT_FOUND, errorBody("not found"));
        }
    }

    private static String contentType(String path) {
        if (path.endsWith(".js")) {
            return "application/javascript; charset=UTF-8";
        }
        if (path.endsWith(".css")) {
            return "text/css; charset=UTF-8";
        }
        return "text/html; charset=UTF-8";
    }

    // ---------- 登录 ----------
    private void login(ChannelHandlerContext ctx, FullHttpRequest req) {
        String ip = clientIp(ctx);
        if (LOGIN_LIMITS.size() > 10000) {
            LOGIN_LIMITS.clear();
        }
        RateLimiter rl = LOGIN_LIMITS.get(ip);
        if (rl == null) {
            RateLimiter fresh = new RateLimiter(10, 60000);
            rl = LOGIN_LIMITS.putIfAbsent(ip, fresh);
            if (rl == null) {
                rl = fresh;
            }
        }
        if (!rl.tryAcquire()) {
            LOG.warn("login rate limited: ip={}", ip);
            json(ctx, req, HttpResponseStatus.TOO_MANY_REQUESTS, errorBody("尝试次数过多,请一分钟后再试"));
            return;
        }
        JsonObject body;
        try {
            body = new JsonParser().parse(req.content().toString(StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new BizException("请求格式错误");
        }
        String username = optString(body, "username");
        LoginResult r;
        try {
            r = auth.login(username, optString(body, "password"));
        } catch (AuthException e) {
            LOG.warn("login failed: username={} ip={} reason={}", username, ip, e.getMessage());
            throw e;
        }
        ChatUser u = chat.provision(r.principal);
        LOG.info("login ok: user={}({}) ip={}", u.name, u.id, ip);
        JsonObject user = new JsonObject();
        user.addProperty("id", u.id);
        user.addProperty("name", u.name);
        JsonObject o = new JsonObject();
        o.addProperty("token", r.token);
        o.add("user", user);
        json(ctx, req, HttpResponseStatus.OK, o.toString());
    }

    private static String optString(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : null;
    }

    // ---------- WebSocket 握手 ----------
    private void handshake(ChannelHandlerContext ctx, FullHttpRequest req, QueryStringDecoder qs) {
        String token = bearer(req, qs);
        ChatUser u;
        try {
            Principal p = auth.verify(token);
            u = chat.provision(p);
        } catch (AuthException e) {
            LOG.warn("ws handshake rejected: ip={} reason={}", clientIp(ctx), e.getMessage());
            json(ctx, req, HttpResponseStatus.UNAUTHORIZED, errorBody(e.getMessage()));
            return;
        }
        ctx.channel().attr(SessionUser.KEY).set(new SessionUser(u.id, u.name, token));
        req.setUri("/ws");
        ctx.fireChannelRead(req.retain());
    }

    // ---------- 文件 ----------
    private void upload(ChannelHandlerContext ctx, FullHttpRequest req, QueryStringDecoder qs) {
        ChatUser u = currentUser(req, qs);
        byte[] data = ByteBufUtil.getBytes(req.content());
        if (data.length == 0) {
            throw new BizException("文件为空");
        }
        String name = cleanName(first(qs, "name"));
        String mime = String.valueOf(req.headers().get(HttpHeaderNames.CONTENT_TYPE)).split(";")[0]
                .trim().toLowerCase();
        if (!IMAGE_MIME.contains(mime) && !AUDIO_MIME.contains(mime)) {
            mime = "application/octet-stream";
        }
        FileMeta f = chat.saveFile(u.id, name, mime, data);
        LOG.info("file uploaded: id={} name={} mime={} size={} by={}", f.id, f.name, f.mime, f.size, u.id);
        JsonObject o = new JsonObject();
        o.addProperty("fileId", f.id);
        o.addProperty("name", f.name);
        o.addProperty("size", f.size);
        o.addProperty("mime", f.mime);
        json(ctx, req, HttpResponseStatus.OK, o.toString());
    }

    private void download(ChannelHandlerContext ctx, FullHttpRequest req, QueryStringDecoder qs, String id) {
        ChatUser u = currentUser(req, qs);
        FileMeta f = id.matches("[A-Za-z0-9-]{1,64}") ? chat.fileMeta(id) : null;
        if (f == null || !chat.canReadFile(u.id, f)) {
            LOG.warn("file not accessible: id={} user={}", id, u.id);
            json(ctx, req, HttpResponseStatus.NOT_FOUND, errorBody("文件不存在"));
            return;
        }
        LOG.debug("file download: id={} name={} user={}", f.id, f.name, u.id);
        boolean inline = IMAGE_MIME.contains(f.mime) || AUDIO_MIME.contains(f.mime);
        String disposition = (inline ? "inline" : "attachment") + "; filename*=UTF-8''" + encode(f.name);
        respond(ctx, req, HttpResponseStatus.OK, f.mime, chat.fileBytes(f), new String[] {
            "Content-Disposition", disposition, "Cache-Control", "private, max-age=3600"});
    }

    private ChatUser currentUser(FullHttpRequest req, QueryStringDecoder qs) {
        return chat.provision(auth.verify(bearer(req, qs)));
    }

    private static String cleanName(String name) {
        String n = name == null ? "file" : name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (n.isEmpty()) {
            n = "file";
        }
        return n.length() > 100 ? n.substring(n.length() - 100) : n;
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- 通用 ----------
    /** 优先取 Authorization 头;浏览器的 WebSocket 和 img 无法带头,退而取 token 查询参数。 */
    private static String bearer(FullHttpRequest req, QueryStringDecoder qs) {
        String h = req.headers().get(HttpHeaderNames.AUTHORIZATION);
        if (h != null && h.startsWith("Bearer ")) {
            return h.substring(7).trim();
        }
        return first(qs, "token");
    }

    private static String first(QueryStringDecoder qs, String key) {
        java.util.List<String> v = qs.parameters().get(key);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    private static String clientIp(ChannelHandlerContext ctx) {
        Object a = ctx.channel().remoteAddress();
        return a instanceof InetSocketAddress ? ((InetSocketAddress) a).getAddress().getHostAddress() : "unknown";
    }

    private static String errorBody(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("error", message);
        return o.toString();
    }

    private static void json(ChannelHandlerContext ctx, FullHttpRequest req, HttpResponseStatus st, String body) {
        respond(ctx, req, st, "application/json; charset=UTF-8", body.getBytes(StandardCharsets.UTF_8), null);
    }

    private static void respond(ChannelHandlerContext ctx, FullHttpRequest req, HttpResponseStatus st,
                                String contentType, byte[] body, String[] extraHeaders) {
        FullHttpResponse resp = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, st, Unpooled.wrappedBuffer(body));
        resp.headers().set(HttpHeaderNames.CONTENT_TYPE, contentType);
        resp.headers().set(HttpHeaderNames.CONTENT_LENGTH, body.length);
        resp.headers().set("X-Content-Type-Options", "nosniff");
        if (contentType.startsWith("text/html")) {
            resp.headers().set("Content-Security-Policy", CSP);
            resp.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-cache");
        } else if (extraHeaders == null) {
            resp.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        }
        if (extraHeaders != null) {
            for (int i = 0; i + 1 < extraHeaders.length; i += 2) {
                resp.headers().set(extraHeaders[i], extraHeaders[i + 1]);
            }
        }
        boolean keepAlive = HttpUtil.isKeepAlive(req);
        // 只记录 path,避免把 query 里的 token 写进日志
        String p = new QueryStringDecoder(req.uri()).path();
        if (p.startsWith("/api/") && !"/api/health".equals(p)) {
            LOG.info("http {} {} -> {} ({}B)", req.method(), p, st.code(), body.length);
        } else {
            LOG.debug("http {} {} -> {} ({}B)", req.method(), p, st.code(), body.length);
        }
        if (keepAlive) {
            resp.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE);
            ctx.writeAndFlush(resp);
        } else {
            ctx.writeAndFlush(resp).addListener(ChannelFutureListener.CLOSE);
        }
    }
}
