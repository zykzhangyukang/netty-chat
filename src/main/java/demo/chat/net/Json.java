package demo.chat.net;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import demo.chat.model.ConvView;
import demo.chat.model.Msg;
import demo.chat.service.ConvItem;

/** 实体到协议 JSON 的转换。协议字段集中在这里,前后端对照方便。 */
final class Json {
    static final Gson GSON = new Gson();

    private Json() {
    }

    static JsonObject msg(Msg m) {
        JsonObject o = new JsonObject();
        o.addProperty("convId", m.convId);
        o.addProperty("seq", m.seq);
        o.addProperty("senderId", m.senderId);
        o.addProperty("senderName", m.senderName == null ? "系统" : m.senderName);
        o.addProperty("clientMsgId", m.clientMsgId);
        o.addProperty("msgType", m.type);
        o.addProperty("status", m.status);
        o.addProperty("createdAt", m.createdAt);
        if (m.replyToSeq != null) {
            o.addProperty("replyToSeq", m.replyToSeq);
        }
        if (m.status != null && m.status == Msg.RECALLED) {
            // 撤回后不再下发原内容
            o.add("payload", new JsonObject());
            o.addProperty("summary", "消息已撤回");
        } else {
            o.add("payload", new JsonParser().parse(m.payload).getAsJsonObject());
            o.addProperty("summary", m.summary);
        }
        return o;
    }

    static JsonObject conv(ConvItem it) {
        ConvView v = it.conv;
        JsonObject o = new JsonObject();
        o.addProperty("id", v.id);
        o.addProperty("convType", v.type);
        o.addProperty("name", v.name == null ? "" : v.name);
        o.addProperty("maxSeq", v.maxSeq);
        o.addProperty("lastReadSeq", v.lastReadSeq);
        o.addProperty("lastAtSeq", v.lastAtSeq);
        o.addProperty("muted", v.muted != null && v.muted == 1);
        o.addProperty("pinned", v.pinned != null && v.pinned == 1);
        o.addProperty("settingsVersion", v.settingsVersion == null ? 0L : v.settingsVersion);
        o.addProperty("unread", Math.max(0, v.maxSeq - v.lastReadSeq));
        o.addProperty("lastMsgAt", v.lastMsgAt);
        if (v.type != null && v.type == 2) {
            o.addProperty("lobby", "lobby".equals(v.singleKey));
            if (v.ownerId != null) {
                o.addProperty("ownerId", v.ownerId);
            }
            if (v.notice != null) {
                o.addProperty("notice", v.notice);
                o.addProperty("noticeAt", v.noticeAt == null ? 0L : v.noticeAt);
            }
        }
        if (v.peerId != null) {
            o.addProperty("peerId", v.peerId);
        }
        if (it.last != null) {
            o.add("last", msg(it.last));
        }
        return o;
    }

    static JsonObject obj(String type) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        return o;
    }
}
