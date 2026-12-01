package demo.chat.dao;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.SelectKey;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface AccountMapper {

    @Select("SELECT * FROM local_account WHERE username = #{username}")
    LocalAccount findByUsername(@Param("username") String username);

    @Insert("INSERT INTO local_account(username, pwd_hash, salt, created_at) "
            + "VALUES(#{username}, #{pwdHash}, #{salt}, #{createdAt})")
    @SelectKey(statement = "SELECT last_insert_rowid()", keyProperty = "id", before = false, resultType = long.class)
    int insert(LocalAccount a);
}
