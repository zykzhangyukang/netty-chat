package demo.chat.msg;

import com.google.gson.JsonObject;

import demo.chat.model.FileMeta;
import demo.chat.service.BizException;

public final class FileHandler implements MessageTypeHandler {
    public static final int TYPE = 3;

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
        if (f == null) {
            throw new BizException("文件不存在");
        }
        JsonObject out = new JsonObject();
        out.addProperty("fileId", f.id);
        out.addProperty("name", f.name);
        out.addProperty("size", f.size);
        return out;
    }

    @Override
    public String summary(JsonObject payload) {
        return "[文件] " + Payloads.clip(Payloads.str(payload, "name"), 40);
    }

    @Override
    public String searchText(JsonObject payload) {
        return Payloads.str(payload, "name");
    }

    @Override
    public MessageTraits traits() {
        return new MessageTraits(true, true, true);
    }
}
