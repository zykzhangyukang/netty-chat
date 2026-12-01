package demo.chat.msg;

import com.google.gson.JsonObject;

import demo.chat.service.BizException;

/** 系统消息(入群、建群等)只能由服务端产生。 */
public final class SystemHandler implements MessageTypeHandler {
    public static final int TYPE = 900;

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
        if (text == null || text.isEmpty()) {
            throw new BizException("系统消息内容为空");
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
    public MessageTraits traits() {
        return new MessageTraits(false, false, false);
    }
}
