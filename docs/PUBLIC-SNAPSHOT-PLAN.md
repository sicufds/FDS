# 公开快照白名单（草稿，待安全主管复核）

规则：白名单复制，不是整目录复制后删。以下为排除项（6）与保留项（776）。还需人工逐个复核：docs/ 下文档、scripts/、各 build.gradle.kts 对 debug.keystore 的引用、内部地址。

## 排除

- `.github/workflows/beta-compile.yml` — 私有发版流程，公开版另写
- `.github/workflows/ci.yml` — 私有发版流程，公开版另写
- `.github/workflows/security-emulator.yml` — 私有发版流程，公开版另写
- `.github/workflows/worker-production-build.yml` — 私有发版流程，公开版另写
- `FDS_gpt.md` — 内部交接记录
- `app/debug.keystore` — 密钥/产物/数据

## 保留（按目录计数）

- `.github/test-trigger` 1 个
- `.gitignore` 1 个
- `PRODUCT.md` 1 个
- `README.md` 1 个
- `RELEASE_NOTES.md` 1 个
- `app/build.gradle.kts` 1 个
- `app/proguard-rules.pro` 1 个
- `app/src` 682 个
- `build.gradle.kts` 1 个
- `docs/ACTION_PROTOCOL.md` 1 个
- `docs/ARCH-V4.md` 1 个
- `docs/ARCHITECTURE.md` 1 个
- `docs/ARM64-LAB.md` 1 个
- `docs/BETA-DEVICE-TESTS.md` 1 个
- `docs/CHARTER.md` 1 个
- `docs/COLLABORATION.md` 1 个
- `docs/CONVERGENCE.md` 1 个
- `docs/D02-CONFIRMATION.md` 1 个
- `docs/EXTENDING.md` 1 个
- `docs/PHONE-DIRECT-API.md` 1 个
- `docs/PHONE-DIRECT.md` 1 个
- `docs/PROGRAM_AS_ACTION.md` 1 个
- `docs/PUBLIC-BETA-GATE.md` 1 个
- `docs/PYTHON-UNDO-HANDOFF.md` 1 个
- `docs/RELAY-PAIRING-PROTOCOL.md` 1 个
- `docs/RELEASE-HISTORY.md` 1 个
- `docs/RUNTIME_V3.md` 1 个
- `docs/SECURITY-PLAN-1217.md` 1 个
- `docs/STORAGE-AUDIT-0b7300f.md` 1 个
- `docs/TOOL-INVENTORY.md` 1 个
- `docs/UNDO-V2.md` 1 个
- `docs/UNIFIED_GRANT.md` 1 个
- `docs/UPDATER-MATRIX.csv` 1 个
- `docs/bridge-protocol.md` 1 个
- `docs/decisions.md` 1 个
- `docs/isolated-script-migration.md` 1 个
- `docs/modules` 24 个
- `gradle.properties` 1 个
- `plugin-llm/build.gradle.kts` 1 个
- `plugin-llm/src` 2 个
- `scripts/PairManifestSigner.java` 1 个
- `scripts/check-arm64-lab.py` 1 个
- `scripts/inventory-fds-apks.py` 1 个
- `scripts/make-pair-manifest.py` 1 个
- `scripts/sign-worker-pair.sh` 1 个
- `scripts/stage-arm64-lab.sh` 1 个
- `scripts/test-arm64-lab.py` 1 个
- `scripts/test-undo-hook.py` 1 个
- `scripts/test-verify-worker-pair.py` 1 个
- `scripts/verify-worker-pair.py` 1 个
- `security-python-worker/build.gradle.kts` 1 个
- `security-python-worker/src` 5 个
- `settings.gradle.kts` 1 个
- `shared/python` 1 个
- `shared/worker-protocol` 1 个
- `tests/relay-mailbox-contract` 6 个
- `tests/relay-v3-draft` 6 个

## 待处理

- app/build.gradle.kts 等引用 debug.keystore 的地方：公开版改为 CI 临时生成测试钥匙（keytool），测试包用独立包名。
- 公开版 workflow：permissions: contents: read；编译+单测+模拟器测试；无 secrets、无 release、无跨仓库写入；不用 pull_request_target。
- 正式签名路径待定。
