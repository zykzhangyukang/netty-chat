package demo.chat.dao;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface TokenMapper {

    @Insert("INSERT INTO auth_token(token_hash, external_id, name, avatar, expire_at) "
            + "VALUES(#{hash}, #{externalId}, #{name}, #{avatar}, #{expireAt})")
    int insert(@Param("hash") String hash, @Param("externalId") String externalId,
               @Param("name") String name, @Param("avatar") String avatar, @Param("expireAt") long expireAt);

    @Select("SELECT token_hash AS tokenHash, external_id AS externalId, name, avatar, expire_at AS expireAt "
            + "FROM auth_token WHERE token_hash = #{hash}")
    TokenRow find(@Param("hash") String hash);

    @Delete("DELETE FROM auth_token WHERE token_hash = #{hash}")
    int delete(@Param("hash") String hash);

    @Delete("DELETE FROM auth_token WHERE expire_at < #{now}")
    int deleteExpired(@Param("now") long now);

    class TokenRow {
        public String tokenHash;
        public String externalId;
        public String name;
        public String avatar;
        public long expireAt;
    }
}
