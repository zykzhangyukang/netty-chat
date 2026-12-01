package demo.chat.msg;

import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.BiFunction;

import demo.chat.model.FileMeta;
import demo.chat.model.Msg;

public final class SendContext {
    public final long userId;
    public final long convId;
    private final Function<String, FileMeta> fileLookup;
    private final BiPredicate<Long, FileMeta> fileReadable;
    private final BiFunction<Long, Long, Msg> sourceLookup;

    public SendContext(long userId, long convId, Function<String, FileMeta> fileLookup,
            BiPredicate<Long, FileMeta> fileReadable, BiFunction<Long, Long, Msg> sourceLookup) {
        this.userId = userId;
        this.convId = convId;
        this.fileLookup = fileLookup;
        this.fileReadable = fileReadable;
        this.sourceLookup = sourceLookup;
    }

    /** 查找文件元数据,并要求文件属于当前发送者,否则返回 null。 */
    public FileMeta ownedFile(String fileId) {
        if (fileId == null) {
            return null;
        }
        FileMeta f = fileLookup.apply(fileId);
        return f != null && f.ownerId == userId ? f : null;
    }

    /** 查找文件元数据,并要求当前发送者有权读取(自己上传,或所在会话中可见),否则返回 null。 */
    public FileMeta readableFile(String fileId) {
        if (fileId == null) {
            return null;
        }
        FileMeta f = fileLookup.apply(fileId);
        return f != null && fileReadable.test(userId, f) ? f : null;
    }

    public Msg sourceMessage(long sourceConvId, long seq) {
        return sourceConvId > 0 && seq > 0 ? sourceLookup.apply(sourceConvId, seq) : null;
    }
}
