# Netty Chat

Java 8 + Netty + MyBatis + SQLite 的即时聊天 demo。无 Redis 等外部中间件,单节点运行。

功能:单聊、群聊(含默认大厅群)、文本/图片/文件/系统消息、已读未读(单聊已读,群聊 x 人已读)、@提醒、引用回复、2 分钟内撤回、历史分页、断线重连后按 seq 补齐、多设备同时在线、`clientMsgId` 幂等去重。

## 运行

```
mvn package
java -jar target/netty-chat-1.0.0.jar
```

打开 http://localhost:8080 。首次用任意用户名和密码登录即自动注册。

## 配置

来自工作目录下可选的 `chat.properties`,也可用 `-Dkey=value` 覆盖。

| 键 | 默认值 | 说明 |
| --- | --- | --- |
| `server.port` | 8080 | 监听端口 |
| `db.path` | ./data/chat.db | SQLite 文件 |
| `file.dir` | ./data/files | 上传文件目录 |
| `upload.max-mb` | 10 | 单文件上限 |
| `auth.provider` | local | 认证实现 |
| `auth.auto-register` | true | 本地认证是否自动注册 |
| `auth.token-ttl-hours` | 12 | token 有效期 |
| `biz.threads` | 16 | 业务线程数 |

## 结构

- `net` 通信层:HTTP 静态资源与 REST、WebSocket 协议编解码、在线表、限流。
- `service` 业务层:会话与消息。消息 `seq` 在会话内严格递增,未读数 = `maxSeq - lastReadSeq`。
- `msg` 消息类型扩展点。
- `auth` 认证扩展点。
- `dao` MyBatis 注解 Mapper,SQLite 使用 WAL,写操作串行,读操作并发。

## 扩展

新增消息类型:实现 `MessageTypeHandler`(校验并规范化 payload、生成摘要、声明 `MessageTraits`),在 `MessageTypeRegistry.defaults()` 注册。消息表以 `type` + JSON `payload` + `payload_ver` 存储,不用改表结构。前端在 `renderBody` 增加对应分支。

新增认证方式:实现 `AuthProvider`(`login`、`verify`、`logout`),返回 `Principal(externalId, name, avatar)`,聊天用户按 `externalId` 自动开通。在 `ChatServer.createAuth` 里按 `auth.provider` 增加分支。接入业务系统时,可实现校验业务 token 或 JWT 的 Provider。

## WebSocket 协议

连接 `/ws?token=...`。

客户端发送:`ping`、`send {convId, clientMsgId, msgType, payload, replyToSeq?, mentions?}`、`read {convId, seq}`、`history {convId, beforeSeq}`、`sync {convId, afterSeq}`、`recall {convId, seq}`、`open_single {userId}`、`create_group {name, userIds}`、`users`。

服务端发送:`init`、`msg`、`ack`、`receipt`、`history`、`sync`、`msg_op`、`conv`、`opened`、`users`、`error`、`pong`。

消息类型:1 文本,2 图片,3 文件,4 合并转发的聊天记录(条目限文本、图片、文件,最多 30 条,文件需发送者有权读取),5 语音(不超过 60 秒,audio/* 文件),6 位置(经纬度加标题),900 系统(仅服务端可发)。

@所有人仅群主可用。群公告每次发布都会写入 `conv_notice` 表,成员可在群聊信息里查看历史公告。

## 测试

- 单元测试:`mvn test`(JUnit 4,临时 SQLite 文件)。
- 冒烟测试:先启动服务,再执行 `node scripts/smoke.js`(需要 Node 22+),覆盖登录、单聊、去重、已读回执、上传下载、撤回、群聊 @。

## 已知限制

- 仅单节点。多节点需要共享在线路由与 token 存储。
- token 持久化在 SQLite(只存 SHA-256 哈希),重启后在有效期内无需重新登录;WebSocket 与文件下载通过查询参数传 token,生产环境应使用 wss,并改用一次性 ticket 或反向代理鉴权。
- 登录限流只按直连 IP,未处理 `X-Forwarded-For`。
- 已读游标直接写库,未做批量延迟落库。
- `JwtAuthProvider`、`HttpAuthProvider` 只留了接口,尚未实现。
- 前端未做浏览器自动化测试。

## 日志

- 使用 logback,配置在 `src/main/resources/logback.xml`。输出到控制台、`logs/chat.log`(按天和 50MB 滚动,保留 30 天)、`logs/chat-error.log`(WARN 及以上)。
- `-Dlog.dir=/path` 修改日志目录,`-Dlog.level=INFO` 修改 `demo.chat` 级别(默认 DEBUG)。
- 把 `demo.chat.dao` 改为 DEBUG 可查看 SQL。
- 密码、token、消息正文不写入日志,只记录用户、会话号、消息类型和长度。

## 消息搜索

- 搜索框输入关键字,会话列表下方出现「聊天记录」,点击结果打开会话并定位到该消息,本地没有时自动向前翻页。
- 服务端用 SQLite FTS5(trigram 分词)建立 `message_fts` 索引,关键字不少于 3 个字符走索引,更短的退化为 LIKE。只搜索自己所在的会话,已撤回消息不可搜。
- 当前索引文本消息正文和文件名。新增类型要参与搜索时,实现 `MessageTypeHandler.searchText`。
- 老数据在首次启动时用 summary 回填(文本消息超过 60 字的部分不在回填范围内)。

## 群管理

- 聊天窗口右上角「···」打开群信息面板:成员列表、邀请、移出、转让群主、改群名、群公告、退出群聊。
- 权限:群主可移出、转让、改名、发公告;任何成员可邀请和退出;群主必须先转让才能退出。大厅和单聊不支持这些操作。群成员上限 200。
- 每次变更写一条系统消息(类型 900)并向成员推送最新会话。被移出或退出的用户收到 `conv_removed`,之后不能收发消息也搜不到该群记录。新成员的未读从加入时刻算起。
- 协议指令:`group_members`、`group_add`(userIds)、`group_kick`(userId)、`group_quit`、`group_transfer`(userId)、`group_rename`(name)、`group_notice`(text)。
- `conv` 表新增 `notice`、`notice_at` 列,已有数据库启动时自动补列。逻辑在 `GroupService`。
