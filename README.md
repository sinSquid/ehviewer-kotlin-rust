# jasmine-kotlin-rust

Jasmine 的 Android 原生版。应用与界面使用 Kotlin 和 Jetpack Compose，漫画协议、取图和图像还原由自研 Rust 核心实现。

## 本地检查

- `python3 tools/workflow.py references` 返回代码对照用的两个固定版本检出路径。同一仓库的工作树共用检出。
- `python3 tools/workflow.py verify-rust` 运行本机 Rust 单元测试。源码、Cargo 配置、工具链和环境一致时复用成功结果。需要复测时加 `--force`。

## 项目文档

- [功能定稿清单](docs/功能定稿清单.md)记录保留和退役功能、数据范围及验收条件。
- [迁移路线图](docs/迁移路线图.md)记录各阶段的目标、完成条件和当前进度。
- [界面选型](docs/UI选型.md)记录阅读应用参考与界面落地方案。
- [实施计划](docs/实施计划.md)记录七个步骤的具体工作、验证方法和交付物。
- [首步验证记录](docs/第一步验证记录.md)记录构建环境、Debug APK 和无窗口模拟器验证。
- [Rust 取图验证记录](docs/第二步验证记录.md)记录离线回归和真实章节的 Python 对照。
- [Compose 阅读验证记录](docs/第三步验证记录.md)记录详情进章节、首图、重试和长图缩放的模拟器验证。
- [浏览与账号接入记录](docs/第四步验证记录.md)记录浏览、网络设置、模拟账号流程和实际验收缺口。
- [阅读进度验收记录](docs/阅读进度验收记录.md)记录本地页码保存和冷启动续读验证。
- [功能收尾验证记录](docs/功能收尾验证记录.md)记录下载、阅读设置、收藏夹和文件格式的相关验证。
- [真实账号写入验收记录](docs/真实账号写入验收记录.md)记录 Pixel 7 上的真实收藏、签到和评论验证结果。
- 后续功能范围、技术决策、开发说明和验收记录随相关工作保存在本仓库的 `docs/` 下。

## 素材署名

浅色和深色缺省封面由 ESO/Y. Beletsky 的管状星云影像裁切、调色而成，采用 CC BY 4.0 授权。 [原片](https://www.eso.org/public/images/yb/) · [授权条款](https://creativecommons.org/licenses/by/4.0/)
