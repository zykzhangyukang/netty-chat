package demo.chat.msg;

import com.google.gson.JsonObject;

import demo.chat.model.FileMeta;
import demo.chat.service.BizException;

/** 语音消息:音频文件由发送者上传,payload 只带文件引用和时长(秒)。 */
public final class VoiceHandler implements MessageTypeHandler {
    public static final int TYPE = 5;
    public static final int MAX_SECONDS = 60;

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
        FileMeta f = ctx.ownedFile(Payloads.str(payload, "fileId"));
        if (f == null || f.mime == null || !f.mime.startsWith("audio/")) {
            throw new BizException("语音文件不存在或类型不正确");
        }
        int sec = Payloads.num(payload, "duration", 0);
        if (sec < 1 || sec > MAX_SECONDS) {
            throw new BizException("语音时长需在 1 到 " + MAX_SECONDS + " 秒之间");
        }
        JsonObject out = new JsonObject();
        out.addProperty("fileId", f.id);
        out.addProperty("duration", sec);
        out.addProperty("size", f.size);
        return out;
    }

    @Override
    public String summary(JsonObject payload) {
        return "[语音] " + Payloads.num(payload, "duration", 0) + "\"";
    }

    @Override
    public MessageTraits traits() {
        return new MessageTraits(true, true, true);
    }
}
