package demo.chat.msg;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import demo.chat.model.FileMeta;
import demo.chat.model.Msg;
import demo.chat.service.BizException;

/** 合并转发的聊天记录。客户端仅提交消息坐标,服务端校验并复制原消息。 */
public final class MergedHandler implements MessageTypeHandler {
    public static final int TYPE = 4;
    private static final int MAX_ITEMS = 30;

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
        JsonElement e = payload.get("items");
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() == 0) {
            throw new BizException("聊天记录不能为空");
        }
        JsonArray in = e.getAsJsonArray();
        if (in.size() > MAX_ITEMS) {
            throw new BizException("聊天记录最多 " + MAX_ITEMS + " 条");
        }
        JsonArray items = new JsonArray();
        for (JsonElement it : in) {
            if (!it.isJsonObject()) {
                throw new BizException("聊天记录格式错误");
            }
            items.add(cleanItem(it.getAsJsonObject(), ctx));
        }
        JsonObject out = new JsonObject();
        String title = Payloads.clip(Payloads.str(payload, "title"), 40);
        out.addProperty("title", title.isEmpty() ? "聊天记录" : title);
        out.add("items", items);
        return out;
    }

    private JsonObject cleanItem(JsonObject src, SendContext ctx) {
        long sourceConvId = Payloads.lng(src, "convId", 0);
        long seq = Payloads.lng(src, "seq", 0);
        Msg original = ctx.sourceMessage(sourceConvId, seq);
        if (original == null || original.status == null || original.status != 0) {
            throw new BizException("原消息不存在或无权转发");
        }
        int t = original.type;
        JsonObject p = new JsonParser().parse(original.payload).getAsJsonObject();
        JsonObject o = new JsonObject();
        o.addProperty("senderName", Payloads.clip(original.senderName, 40));
        o.addProperty("time", original.createdAt);
        o.addProperty("msgType", t);
        if (t == TextHandler.TYPE) {
            o.addProperty("text", Payloads.str(p, "text"));
        } else if (t == ImageHandler.TYPE || t == FileHandler.TYPE) {
            FileMeta f = ctx.readableFile(Payloads.str(p, "fileId"));
            if (f == null || (t == ImageHandler.TYPE && !f.mime.startsWith("image/"))) {
                throw new BizException("聊天记录中的文件不存在或无权访问");
            }
            o.addProperty("fileId", f.id);
            o.addProperty("name", f.name);
            o.addProperty("size", f.size);
            if (t == ImageHandler.TYPE) {
                o.addProperty("width", Payloads.num(p, "width", 0));
                o.addProperty("height", Payloads.num(p, "height", 0));
            }
        } else {
            throw new BizException("聊天记录包含不支持的消息类型");
        }
        return o;
    }

    @Override
    public String summary(JsonObject payload) {
        return "[聊天记录] " + Payloads.clip(Payloads.str(payload, "title"), 30);
    }

    @Override
    public String searchText(JsonObject payload) {
        StringBuilder sb = new StringBuilder();
        JsonElement e = payload.get("items");
        if (e != null && e.isJsonArray()) {
            for (JsonElement it : e.getAsJsonArray()) {
                JsonObject o = it.getAsJsonObject();
                String s = o.has("text") ? Payloads.str(o, "text") : Payloads.str(o, "name");
                if (s != null) {
                    sb.append(s).append(' ');
                }
            }
        }
        return sb.toString();
    }

    @Override
    public MessageTraits traits() {
        return new MessageTraits(true, true, true);
    }
}
