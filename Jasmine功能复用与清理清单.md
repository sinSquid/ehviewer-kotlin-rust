# Jasmine 功能复用与清理清单

配合[工程任务](任务拆解以及工程落地流程.md)使用。以下为迁移计划。S02 先停用旧入口，替换完成并通过验收后再清理无引用实现。文件名用于定位，混合新旧逻辑的文件按职责处理。

## M1 隔离记录

新入口位于 app/src/main/kotlin，旧 app/src/main/java 不参与编译。旧 reader 模块仅编入 Rust 单元测试，APK 不申请网络权限。以下为原调用点与后续替换阶段。

| 旧调用点 | 后续处理 |
| --- | --- |
| MainActivity、PublicReads、ReaderGateway、reader/routes.rs | S04 至 S08 替换启动请求、会话和列表详情 |
| AlbumScreen、ChapterPageCache、ReaderPreload、reader.rs | S08 至 S10 去除章节与旧图像还原，接入画廊取图 |
| DailyCheckIn、DownloadQueue、OfflineDownloads | 签到停用，S14 至 S15 重接下载任务 |
| 旧图标及资源 | 已改用 eh_launcher，S18 复核无引用资源 |

## 直接保留

- [x] S01 保留 Gradle、Cargo 和 JNI 调用方式，核对独立打包与加载。
- [ ] S02 保留 JasmineTheme、JasmineDialog、JasmineModal、JasmineToast 和 JasmineSelect，验证深浅主题。
- [ ] S10 保留 ZoomPage 缩放交互，验证双击与滑动翻页互不干扰。

## 适配后保留

- [ ] S06 至 S08 复用 CatalogScreen、DiscoverSearch、DiscoverControls、AlbumScreen 的列表、搜索和详情布局，替换筛选条件和字段。
- [ ] S09 至 S10 适配 ReaderPreload、ChapterPageCache，缓存按站点、会话范围、画廊、页和画质隔离。回滚时已回收图片能重载。
- [ ] S11 适配 ReadingProgress、HistoryScreen 和 ReaderBookmarks，按画廊和页定位，验证进程重建。
- [ ] S12 适配 FavoriteFolders 和 FavoriteDirectory，远端分类变化不得删除本地收藏。
- [ ] S14 至 S15 适配 DownloadQueue、OfflineDownloads、OfflineShelf，整本下载不再使用章节选择。
- [ ] S16 复用 DisplaySettings、CacheSettings 和 NetworkSettings 的设置入口，移除无对应行为的旧选项。

## 替换实现

- [ ] S03 至 S04 替换 ReaderGateway、PublicReads 和 Rust 路由的旧协议，核对双端字段与异常映射。
- [ ] S05 替换 Account、LoginValidation 的认证流程，核对 SessionVault。仅账密和网页登录，退出后验证网页与原生会话均失效。
- [ ] S08 替换 Discussion 的评论来源，只保留浏览与展开。
- [ ] S09 替换图片解析和资源请求，按普通图与原图分别验证。

## 彻底移除

- [ ] S01 至 S05 清理旧应用标识、旧站点域名、备用线路、签到入口及 DailyCheckIn 对应任务，保留必要许可与署名。
- [ ] S08 至 S11 清理章节目录、跨章跳转、旧站专属互动与图片还原算法。
- [ ] S18 检查运行时代码、打包资源及脚本中的旧请求目标、无效入口和绝对路径。实测冷启动、后台恢复与下载均无旧站请求。
