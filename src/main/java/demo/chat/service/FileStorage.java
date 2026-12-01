package demo.chat.service;

import java.io.IOException;

/** 文件存储抽象。demo 用本地磁盘实现,以后可以换 S3、OSS。 */
public interface FileStorage {

    void save(String key, byte[] data) throws IOException;

    byte[] load(String key) throws IOException;
}
