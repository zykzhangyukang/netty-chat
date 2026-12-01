package demo.chat;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** 读取 chat.properties(工作目录,可选),并允许用 -Dkey=value 覆盖。 */
public final class AppConfig {
    private final Properties props = new Properties();

    public AppConfig(String file) {
        try (InputStream in = new FileInputStream(file)) {
            props.load(new java.io.InputStreamReader(in, "UTF-8"));
        } catch (IOException ignore) {
            // 配置文件可选,缺省值足够 demo 运行
        }
    }

    public String get(String key, String def) {
        String v = System.getProperty(key);
        if (v == null) {
            v = props.getProperty(key);
        }
        return v == null ? def : v.trim();
    }

    public int getInt(String key, int def) {
        return Integer.parseInt(get(key, String.valueOf(def)));
    }
}
