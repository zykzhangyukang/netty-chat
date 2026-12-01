package demo.chat.service;

/** 业务错误,message 可以直接展示给用户。 */
public class BizException extends RuntimeException {
    public BizException(String message) {
        super(message);
    }
}
