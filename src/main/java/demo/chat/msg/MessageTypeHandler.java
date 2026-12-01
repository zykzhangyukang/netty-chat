package demo.chat.msg;

import com.google.gson.JsonObject;

import demo.chat.service.BizException;

/** 一种消息类型的服务端处理器。新增类型:实现该接口并在 MessageTypeRegistry 注册。 */
public interface MessageTypeHandler {

    int type();

    /** 当前载荷结构版本,写入 message.payload_ver。 */
    int currentVersion();

    /** 校验并规范化载荷,只保留已知字段。不合法抛 BizException。 */
    JsonObject validate(JsonObject payload, SendContext ctx) throws BizException;

    /** 纯文本摘要,用于会话列表预览和通知。 */
    String summary(JsonObject payload);

    /** 全文检索文本。返回 null 表示该类型不参与搜索(默认)。 */
    default String searchText(JsonObject payload) {
        return null;
    }

    MessageTraits traits();
}
