package demo.chat.service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public final class LocalFileStorage implements FileStorage {
    private final File root;

    public LocalFileStorage(String dir) {
        this.root = new File(dir).getAbsoluteFile();
        this.root.mkdirs();
    }

    /** key 只允许字母数字和连字符,杜绝路径穿越。 */
    private File resolve(String key) throws IOException {
        if (key == null || !key.matches("[A-Za-z0-9-]{1,64}")) {
            throw new IOException("illegal key");
        }
        return new File(root, key);
    }

    @Override
    public void save(String key, byte[] data) throws IOException {
        Files.write(resolve(key).toPath(), data);
    }

    @Override
    public byte[] load(String key) throws IOException {
        return Files.readAllBytes(resolve(key).toPath());
    }
}
