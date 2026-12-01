package demo.chat;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import demo.chat.auth.Principal;
import demo.chat.dao.Db;
import demo.chat.msg.MessageTypeRegistry;
import demo.chat.service.BizException;
import demo.chat.service.ChatService;
import demo.chat.service.GroupService;
import demo.chat.service.LocalFileStorage;
import demo.chat.service.MessageService;
import demo.chat.model.FileMeta;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Collections;

import static org.junit.Assert.*;

public class MessageServiceTest {
    private File dir;
    private Db db;
    private ChatService chat;
    private MessageService msgs;
    private long alice, bob, carol, conv;

    @Before
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("chat-test").toFile();
        db = new Db(new File(dir, "t.db").getPath());
        chat = new ChatService(db, new LocalFileStorage(new File(dir, "files").getPath()));
        msgs = new MessageService(db, MessageTypeRegistry.defaults(), chat);
        alice = chat.provision(new Principal("a", "alice", null)).id;
        bob = chat.provision(new Principal("b", "bob", null)).id;
        carol = chat.provision(new Principal("c", "carol", null)).id;
        conv = chat.openSingle(alice, bob);
    }

    @After
    public void tearDown() {
        File[] fs = dir.listFiles();
        if (fs != null) { for (File f : fs) { deleteAll(f); } }
        dir.delete();
    }

    private static void deleteAll(File f) {
        File[] c = f.listFiles();
        if (c != null) { for (File x : c) { deleteAll(x); } }
        f.delete();
    }

    private static JsonObject text(String t) {
        JsonObject o = new JsonObject();
        o.addProperty("text", t);
        return o;
    }

    private MessageService.SendResult text(long user, String cid, String t) {
        return msgs.send(user, conv, cid, 1, text(t), null, Collections.<Long>emptyList());
    }

    @Test
    public void seqIncreases() {
        assertEquals(1L, text(alice, "c1", "a").msg.seq.longValue());
        assertEquals(2L, text(bob, "c2", "b").msg.seq.longValue());
    }

    @Test
    public void personalSettingsHavePersistentMonotonicVersion() {
        assertEquals(0L, chat.convItem(conv, alice).conv.settingsVersion.longValue());
        chat.updateSetting(alice, conv, true, null);
        assertEquals(1L, chat.convItem(conv, alice).conv.settingsVersion.longValue());
        chat.updateSetting(alice, conv, null, true);
        assertEquals(2L, chat.convItem(conv, alice).conv.settingsVersion.longValue());
        assertEquals(0L, chat.convItem(conv, bob).conv.settingsVersion.longValue());

        Db reopened = new Db(new File(dir, "t.db").getPath());
        ChatService restored = new ChatService(reopened, new LocalFileStorage(new File(dir, "files").getPath()));
        assertEquals(2L, restored.convItem(conv, alice).conv.settingsVersion.longValue());
        assertEquals(1, restored.convItem(conv, alice).conv.muted.intValue());
        assertEquals(1, restored.convItem(conv, alice).conv.pinned.intValue());
    }

    @Test
    public void existingDatabaseAddsSettingsVersionColumn() throws Exception {
        File legacy = new File(dir, "legacy.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + legacy.getPath());
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE conv_member (conv_id INTEGER, user_id INTEGER, muted INTEGER, "
                    + "joined_at INTEGER, PRIMARY KEY (conv_id, user_id))");
        }
        new Db(legacy.getPath());
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + legacy.getPath());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(conv_member)")) {
            boolean found = false;
            while (rs.next()) {
                if ("settings_version".equals(rs.getString("name"))) {
                    found = true;
                    assertEquals("0", rs.getString("dflt_value"));
                }
            }
            assertTrue(found);
        }
    }

    @Test
    public void duplicateClientMsgIdReturnsSameMessage() {
        MessageService.SendResult a = text(alice, "same", "a");
        MessageService.SendResult b = text(alice, "same", "a");
        assertTrue(b.duplicate);
        assertEquals(a.msg.seq, b.msg.seq);
        assertEquals(1, msgs.history(alice, conv, 0, 50).msgs.size());
    }

    @Test
    public void duplicateMergedForwardSurvivesSourceRecall() {
        text(alice, "original", "before recall");
        long group = chat.createGroup(bob, "forward", Collections.singletonList(carol));
        MessageService.SendResult first = msgs.send(bob, group, "forward-retry", 4, merged(conv, 1), null, null);
        msgs.recall(alice, conv, 1);
        MessageService.SendResult retry = msgs.send(bob, group, "forward-retry", 4, merged(conv, 1), null, null);
        assertTrue(retry.duplicate);
        assertEquals(first.msg.id, retry.msg.id);
        assertEquals(1, msgs.history(carol, group, 0, 30).msgs.size());
    }

    @Test
    public void readCursorOnlyMovesForward() {
        text(alice, "c1", "1"); text(alice, "c2", "2"); text(alice, "c3", "3");
        assertEquals(3L, msgs.markRead(bob, conv, 3).seq);
        assertEquals(-1L, msgs.markRead(bob, conv, 1).seq);
        assertEquals(3L, chat.convItem(conv, bob).conv.lastReadSeq.longValue());
    }

    @Test
    public void unreadCountComesFromSeqGap() {
        text(alice, "c1", "1"); text(alice, "c2", "2");
        long unread = chat.convItem(conv, bob).conv.maxSeq - chat.convItem(conv, bob).conv.lastReadSeq;
        assertEquals(2L, unread);
        msgs.markRead(bob, conv, 2);
        assertEquals(0L, chat.convItem(conv, bob).conv.maxSeq - chat.convItem(conv, bob).conv.lastReadSeq);
    }

    @Test(expected = BizException.class)
    public void nonMemberCannotSend() {
        text(carol, "x", "hi");
    }

    @Test(expected = BizException.class)
    public void clientCannotSendSystemType() {
        msgs.send(alice, conv, "s1", 900, text("hack"), null, Collections.<Long>emptyList());
    }

    @Test(expected = BizException.class)
    public void emptyTextRejected() {
        text(alice, "e", "   ");
    }

    @Test
    public void recallOwnMessageWithinWindow() {
        text(alice, "c1", "oops");
        assertEquals(1, msgs.recall(alice, conv, 1).msg.status.intValue());
    }

    @Test(expected = BizException.class)
    public void cannotRecallOthersMessage() {
        text(alice, "c1", "x");
        msgs.recall(bob, conv, 1);
    }

    @Test(expected = BizException.class)
    public void cannotRecallAfterWindow() {
        text(alice, "c1", "x");
        db.write(s -> {
            try (PreparedStatement ps = s.getConnection().prepareStatement("UPDATE message SET created_at = 1")) {
                ps.executeUpdate();
            } catch (Exception e) { throw new RuntimeException(e); }
            return null;
        });
        msgs.recall(alice, conv, 1);
    }

    @Test
    public void systemMessageGetsSeq() {
        long gid = chat.createGroup(alice, "g", Collections.singletonList(bob));
        MessageService.SendResult r = msgs.sendSystem(gid, "welcome");
        assertEquals(900, r.msg.type.intValue());
        assertTrue(r.msg.seq >= 1);
    }

    @Test
    public void syncReturnsMessagesAfterSeq() {
        text(alice, "c1", "1"); text(alice, "c2", "2"); text(alice, "c3", "3");
        assertEquals(2, msgs.sync(bob, conv, 1).msgs.size());
    }

    @Test(expected = BizException.class)
    public void nonMemberCannotReadHistory() {
        msgs.history(carol, conv, 0, 20);
    }

    @Test
    public void filenameContainingForeignFileIdDoesNotGrantAccess() {
        FileMeta secret = chat.saveFile(alice, "secret.txt", "application/octet-stream", new byte[] {1});
        FileMeta bait = chat.saveFile(carol, secret.id + ".txt", "application/octet-stream", new byte[] {2});
        long ownConv = chat.openSingle(carol, alice);
        // A user-controlled filename must not grant access to a different file.
        JsonObject p = new JsonObject();
        p.addProperty("fileId", bait.id);
        msgs.send(carol, ownConv, "bait", 3, p, null, null);
        assertFalse(chat.canReadFile(carol, secret));
        assertTrue(chat.canReadFile(alice, bait));
        p.addProperty("fileId", secret.id);
        msgs.send(alice, ownConv, "real", 3, p, null, null);
        assertTrue(chat.canReadFile(carol, secret));
        msgs.recall(alice, ownConv, 2);
        assertFalse(chat.canReadFile(carol, secret));
    }

    private JsonObject mergedItem(long sourceConv, long seq) {
        JsonObject item = new JsonObject();
        item.addProperty("convId", sourceConv);
        item.addProperty("seq", seq);
        item.addProperty("senderName", "forged");
        item.addProperty("text", "forged text");
        return item;
    }

    private JsonObject merged(long sourceConv, long seq) {
        JsonObject p = new JsonObject();
        JsonArray items = new JsonArray();
        items.add(mergedItem(sourceConv, seq));
        p.add("items", items);
        return p;
    }

    @Test
    public void mergedForwardUsesOriginalMessageNotClientClaims() {
        text(alice, "original", "real text");
        long group = chat.createGroup(bob, "g", Collections.singletonList(carol));
        MessageService.SendResult sent = msgs.send(bob, group, "forward", 4, merged(conv, 1), null, null);
        JsonObject p = new JsonParser().parse(sent.msg.payload).getAsJsonObject();
        JsonObject item = p.getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals("alice", item.get("senderName").getAsString());
        assertEquals("real text", item.get("text").getAsString());
        assertEquals(1, item.get("msgType").getAsInt());
    }

    @Test(expected = BizException.class)
    public void cannotMergeForwardFromForeignConversation() {
        text(alice, "original", "private");
        msgs.send(carol, chat.createGroup(carol, "g", Collections.singletonList(bob)),
                "forged", 4, merged(conv, 1), null, null);
    }

    @Test(expected = BizException.class)
    public void cannotMergeForwardRecalledMessage() {
        text(alice, "original", "private");
        msgs.recall(alice, conv, 1);
        msgs.send(bob, conv, "forged", 4, merged(conv, 1), null, null);
    }

    @Test
    public void mergedForwardFilesAreIndexedForRecipients() {
        FileMeta f = chat.saveFile(alice, "f.txt", "application/octet-stream", new byte[] {1});
        JsonObject p = new JsonObject();
        p.addProperty("fileId", f.id);
        msgs.send(alice, conv, "f", 3, p, null, null);
        long group = chat.createGroup(bob, "g", Collections.singletonList(carol));
        assertFalse(chat.canReadFile(carol, f));
        msgs.send(bob, group, "forward", 4, merged(conv, 1), null, null);
        assertTrue(chat.canReadFile(carol, f));
    }

    @Test
    public void recipientCanForwardReceivedFileAndImage() {
        FileMeta file = chat.saveFile(alice, "report.txt", "application/octet-stream", new byte[] {1});
        FileMeta image = chat.saveFile(alice, "photo.png", "image/png", new byte[] {2});
        JsonObject filePayload = new JsonObject();
        filePayload.addProperty("fileId", file.id);
        JsonObject imagePayload = new JsonObject();
        imagePayload.addProperty("fileId", image.id);
        msgs.send(alice, conv, "file", 3, filePayload, null, null);
        msgs.send(alice, conv, "image", 2, imagePayload, null, null);
        long group = chat.createGroup(bob, "g", Collections.singletonList(carol));
        msgs.send(bob, group, "file-forward", 3, filePayload, null, null);
        msgs.send(bob, group, "image-forward", 2, imagePayload, null, null);
        assertTrue(chat.canReadFile(carol, file));
        assertTrue(chat.canReadFile(carol, image));
    }

    @Test(expected = BizException.class)
    public void unrelatedUserCannotForwardFile() {
        FileMeta file = chat.saveFile(alice, "private.txt", "application/octet-stream", new byte[] {1});
        JsonObject p = new JsonObject();
        p.addProperty("fileId", file.id);
        msgs.send(carol, chat.createGroup(carol, "g", Collections.singletonList(bob)),
                "unauthorized", 3, p, null, null);
    }

    @Test
    public void oldMessagesAreIndexedWhenSchemaIsUpgraded() {
        FileMeta f = chat.saveFile(alice, "old.txt", "application/octet-stream", new byte[] {1});
        JsonObject p = new JsonObject();
        p.addProperty("fileId", f.id);
        msgs.send(alice, conv, "old", 3, p, null, null);
        db.write(s -> {
            try (java.sql.Statement st = s.getConnection().createStatement()) {
                st.execute("DROP TABLE message_file");
                st.execute("DROP TABLE schema_migration");
            } catch (Exception e) { throw new RuntimeException(e); }
            return null;
        });
        Db upgraded = new Db(new File(dir, "t.db").getPath());
        ChatService restored = new ChatService(upgraded, new LocalFileStorage(new File(dir, "files").getPath()));
        assertTrue(restored.canReadFile(bob, f));
        // Opening the database again must not duplicate existing references.
        Db reopened = new Db(new File(dir, "t.db").getPath());
        assertTrue(new ChatService(reopened, new LocalFileStorage(new File(dir, "files").getPath()))
                .canReadFile(bob, f));
    }

    @Test
    public void groupReadStatesReflectCurrentMembers() {
        long group = chat.createGroup(alice, "g", Collections.singletonList(bob));
        GroupService groups = new GroupService(db);
        groups.add(alice, group, Collections.singletonList(carol));
        assertEquals(3, msgs.readStates(alice, group).size());
        groups.kick(alice, group, carol);
        assertEquals(2, msgs.readStates(alice, group).size());
    }

    @Test
    public void removedMemberCannotReadHistoryOrSync() {
        long group = chat.createGroup(alice, "g", Collections.singletonList(bob));
        msgs.send(alice, group, "before", 1, text("private"), null, null);
        new GroupService(db).kick(alice, group, bob);
        try {
            msgs.history(bob, group, 0, 30);
            fail("removed member could read history");
        } catch (BizException expected) {
            // Access must be checked even for conversations that still have messages.
        }
        try {
            msgs.sync(bob, group, 0);
            fail("removed member could sync messages");
        } catch (BizException expected) {
            // No messages should be returned after removal.
        }
    }

    @Test
    public void removedMemberCannotRecallOwnMessage() {
        long group = chat.createGroup(alice, "g", Collections.singletonList(bob));
        msgs.send(bob, group, "own", 1, text("before leaving"), null, null);
        new GroupService(db).kick(alice, group, bob);
        try {
            msgs.recall(bob, group, 1);
            fail("removed member could recall a message");
        } catch (BizException expected) {
            assertEquals(0, msgs.history(alice, group, 0, 30).msgs.get(0).status.intValue());
        }
    }
}
