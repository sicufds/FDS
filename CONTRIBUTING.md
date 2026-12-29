# 参与 FDS

## 不会写代码也能帮忙

- 试用后把问题和想法写到 [Issue](https://github.com/sicufds/FDS/issues/new/choose)。
- 写一个插件，分享你是怎么做的。从应用里的插件说明书开始就行。

## 改代码

1. 改动比较大时，先开一个 Issue 说说想法，免得白做。
2. 每个提交只做一件事，说清楚为什么改。
3. 提交前跑一遍：`gradle :app:testDebugUnitTest :app:assembleDebug`（JDK 17、Gradle 8.11）。
4. 新增或修改界面文字，按 [文案规范](docs/DESIGN.md#7-文字) 写，`WordingTest` 会检查。
5. 改到权限、撤回、配对、更新、插件隔离的，要有对应的测试。

几条不变的规则：

- 所有操作都走同一个入口（`RequestCoordinator`），不另开执行路径。
- 付款、密码、银行应用、用户本人的社交账号发送，任何级别都不放开。
- 不加统计、广告和自动上报。
- 不提交钥匙、令牌和个人信息。

更多背景：[产品定位](PRODUCT.md)、[权限架构](docs/FDS-CAGE.md)、[插件](docs/PLUGIN-SDK.md)、[界面规范](docs/DESIGN.md)。

提交的代码以 Apache License 2.0 授权。
