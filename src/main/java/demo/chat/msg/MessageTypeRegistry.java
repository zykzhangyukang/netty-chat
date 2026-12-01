package demo.chat.msg;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class MessageTypeRegistry {
    private final Map<Integer, MessageTypeHandler> handlers = new ConcurrentHashMap<Integer, MessageTypeHandler>();

    public MessageTypeRegistry register(MessageTypeHandler h) {
        if (handlers.putIfAbsent(h.type(), h) != null) {
            throw new IllegalStateException("duplicate message type " + h.type());
        }
        return this;
    }

    public MessageTypeHandler get(int type) {
        return handlers.get(type);
    }

    public static MessageTypeRegistry defaults() {
        return new MessageTypeRegistry()
                .register(new TextHandler())
                .register(new ImageHandler())
                .register(new FileHandler())
                .register(new MergedHandler())
                .register(new VoiceHandler())
                .register(new LocationHandler())
                .register(new SystemHandler());
    }
}
