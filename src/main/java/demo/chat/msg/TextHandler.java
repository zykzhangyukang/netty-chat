package demo.chat.msg;

import com.google.gson.JsonObject;

import demo.chat.service.BizException;

public final class TextHandler implements MessageTypeHandler {
    public static final int TYPE = 1;
    private static final int MAX_LEN = 4000;

    @Override
    public int type() {
        return TYPE;
    }

    @Override
    public int currentVersion() {
        return 1;
    }

    @Override
    public JsonObject validate(JsonObject payload, SendContext ctx) {
        String text = Payloads.str(payload, "text");
        if (text == null || text.trim().isEmpty()) {
            throw new BizException("消息内容不能为空");
        }
        if (text.length() > MAX_LEN) {
            throw new BizException("消息过长,最多 " + MAX_LEN + " 字");
        }
        JsonObject out = new JsonObject();
        out.addProperty("text", text);
        return out;
    }

    @Override
    public String summary(JsonObject payload) {
        return Payloads.clip(Payloads.str(payload, "text"), 60);
    }

    @Override
    public String searchText(JsonObject payload) {
        return Payloads.str(payload, "text");
    }

    @Override
    public MessageTraits traits() {
        return new MessageTraits(true, true, true);
    }
}
