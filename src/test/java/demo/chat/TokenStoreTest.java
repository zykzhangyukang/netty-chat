package demo.chat;

import demo.chat.auth.Principal;
import demo.chat.auth.TokenStore;
import demo.chat.dao.Db;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;

import static org.junit.Assert.*;

public class TokenStoreTest {
    @Test
    public void concurrentVerificationCannotResurrectRevokedToken() throws Exception {
        File dir = Files.createTempDirectory("chat-token-test").toFile();
        try {
            Db db = new Db(new File(dir, "tokens.db").getPath());
            TokenStore issuer = new TokenStore(db, 60000);
            String token = issuer.issue(new Principal("alice", "alice", null));
            TokenStore store = new TokenStore(db, 60000);
            CountDownLatch go = new CountDownLatch(1);
            Thread verify = new Thread(() -> {
                try {
                    go.await();
                    for (int i = 0; i < 200; i++) { store.get(token); }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            verify.start();
            go.countDown();
            store.remove(token);
            verify.join();
            assertNull(store.get(token));
            assertNull(new TokenStore(db, 60000).get(token));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File file : files) { file.delete(); }
            }
            dir.delete();
        }
    }
}
