package demo.chat.msg;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import demo.chat.service.BizException;

/** 位置消息:经纬度加名称和地址。不依赖任何地图服务,前端按坐标生成外链。 */
public final class LocationHandler implements MessageTypeHandler {
    public static final int TYPE = 6;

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
        double lat = coord(payload, "lat", 90);
        double lng = coord(payload, "lng", 180);
        String title = Payloads.clip(Payloads.str(payload, "title"), 60);
        JsonObject out = new JsonObject();
        out.addProperty("lat", lat);
        out.addProperty("lng", lng);
        out.addProperty("title", title.isEmpty() ? "位置" : title);
        out.addProperty("address", Payloads.clip(Payloads.str(payload, "address"), 100));
        return out;
    }

    private static double coord(JsonObject o, String key, double limit) {
        JsonElement e = o.get(key);
        double v;
        try {
            v = e != null && e.isJsonPrimitive() ? e.getAsDouble() : Double.NaN;
        } catch (NumberFormatException ex) {
            v = Double.NaN;
        }
        if (Double.isNaN(v) || Double.isInfinite(v) || Math.abs(v) > limit) {
            throw new BizException("位置坐标不合法");
        }
        // 保留 6 位小数(约 0.1 米),避免上传多余精度
        return Math.round(v * 1e6) / 1e6;
    }

    @Override
    public String summary(JsonObject payload) {
        return "[位置] " + Payloads.clip(Payloads.str(payload, "title"), 40);
    }

    @Override
    public String searchText(JsonObject payload) {
        return Payloads.str(payload, "title") + " " + Payloads.str(payload, "address");
    }

    @Override
    public MessageTraits traits() {
        return new MessageTraits(true, true, true);
    }
}
