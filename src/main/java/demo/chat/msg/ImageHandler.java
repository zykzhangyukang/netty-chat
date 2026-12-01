package demo.chat.msg;

import com.google.gson.JsonObject;

import demo.chat.model.FileMeta;
import demo.chat.service.BizException;

public final class ImageHandler implements MessageTypeHandler {
    public static final int TYPE = 2;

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
        FileMeta f = ctx.readableFile(Payloads.str(payload, "fileId"));
        if (f == null || !f.mime.startsWith("image/")) {
            throw new BizException("图片不存在或类型不正确");
        }
        JsonObject out = new JsonObject();
        out.addProperty("fileId", f.id);
        out.addProperty("name", f.name);
        out.addProperty("size", f.size);
        out.addProperty("width", Math.max(0, Math.min(Payloads.num(payload, "width", 0), 20000)));
        out.addProperty("height", Math.max(0, Math.min(Payloads.num(payload, "height", 0), 20000)));
        return out;
    }

    @Override
    public String summary(JsonObject payload) {
        return "[图片]";
    }

    @Override
    public MessageTraits traits() {
        return new MessageTraits(true, true, true);
    }
}
