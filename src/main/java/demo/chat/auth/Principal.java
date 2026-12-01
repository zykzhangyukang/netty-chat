package demo.chat.auth;

/** 认证后的统一身份。externalId 是业务系统里的用户标识。 */
public final class Principal {
    public final String externalId;
    public final String name;
    public final String avatar;

    public Principal(String externalId, String name, String avatar) {
        this.externalId = externalId;
        this.name = name;
        this.avatar = avatar;
    }
}
