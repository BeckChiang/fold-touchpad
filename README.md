# 折叠触控板

[![build](https://github.com/BeckChiang/fold-touchpad/actions/workflows/build.yml/badge.svg)](https://github.com/BeckChiang/fold-touchpad/actions/workflows/build.yml)

仓库 <https://github.com/BeckChiang/fold-touchpad> · MIT · 状态：**P6（摇杆滚动条 + 定向注入 + 自适应图标 + 界面优化）· 最新包 `0.8.0-p6`**

目标：在 **Galaxy Z Fold8 Ultra** 上做一块「虚拟触控板」——手指在浮层上滑动，Shizuku（shell uid）把 `SOURCE_MOUSE` 事件注入系统输入链路，屏幕任意位置的光标随之移动、点击、拖拽、滚动。P0 不通原计划直接停项，实测已通过；P1 注入内核、P2 浮层手势均已在真机验证。

验证记录：[P0](docs/P0-验证记录.md) · [P1](docs/P1-验证记录.md) · [P2](docs/P2-验证记录.md) · [P2.1 修复记录](docs/P2.1-修复记录.md) · [P3](docs/P3-验证记录.md) · [P4](docs/P4-验证记录.md) · [P6](docs/P6-验证记录.md)

## 结构

```
├── app/
│   ├── build.gradle.kts                     # minSdk 31 / compileSdk 36，aidl + buildConfig
│   └── src/main/
│       ├── AndroidManifest.xml              # 只有 MainActivity + ShizukuProvider，UserService 不进清单
│       ├── aidl/dev/recko/foldtouchpad/core/ITouchInjector.aidl
│       └── java/dev/recko/foldtouchpad/
│           ├── MainActivity.kt              # 入口：授权/绑定/自检 + 进入 P2、P3
│           ├── P1Activity.kt                # P1 测试台：内核控制 + 目标控件 + 触控板 PadView
│           ├── P2Activity.kt                # P2 控制台：板尺寸/放大/滚动带/惯性/光标样式（内屏外屏各一套）
│           ├── AutoActivity.kt              # P3 设置：使用情况访问 + 黑名单勾选 + 自动模式开关
│           ├── ControlActivity.kt           # 外部调用入口（Tasker/Routines/快捷方式发 Intent）
│           ├── TouchpadTileService.kt       # 快捷设置磁贴
│           └── core/
│               ├── Injector.kt              # 反射 InputManager#injectInputEvent，构造 SOURCE_MOUSE 事件
│               ├── PointerKernel.kt         # 120Hz 合帧 + 加速曲线 + 边界钳制 + 统计
│               ├── PadProfile.kt            # 内屏/外屏各自一套参数（含惯性、光标样式）
│               ├── PadView.kt               # 触发层：主区移动/轻点/长按拖拽 + 右侧滚动带
│               ├── CursorLayerView.kt       # 光标层：脏矩形重绘 + 4 种样式 + 空闲淡化
│               ├── PointerOverlayService.kt # 浮层前台服务：两个窗口 + 惯性 + 让位注入
│               ├── OverlayControl.kt        # 启动/停止/切换的统一切口
│               ├── AutoSwitch.kt            # 白名单持久化 + 使用情况访问 + 前台包名
│               ├── AutoWatchService.kt      # 自动模式看守服务（唯一常驻组件，2s 轮询）
│               └── TouchInjectorService.kt  # Shizuku UserService，跑在 shell uid
├── tools/
│   ├── fetch.mjs                            # node fetch 下载器（沙箱里 curl 的 schannel 不可用）
│   └── install-toolchain.sh                 # 下载并解压 Gradle 8.9 + Android cmdline-tools 到本目录
├── sdk/                                     # 由 install-toolchain.sh 生成（cmdline-tools / platform-tools / platforms）
└── tools/gradle-8.9/                        # 由 install-toolchain.sh 生成
```

## 为什么注入必须发生在 UserService 里

`INJECT_EVENTS` 是 signature 级权限，只发给 shell(2000)、root(0)、system(1000)。App 主进程即便拿到 Shizuku 授权也只是「能指挥 shell 替它干活」，真正调用 `injectInputEvent` 的必须是 shell 进程本身 —— 所以注入代码放在 `UserService`，主进程只负责算坐标、发 binder 调用。

`UserService` 由 Shizuku 用 `app_process` 拉起，因此 hidden API（`InputManager#injectInputEvent`、`MotionEvent#setButtonState`、`MotionEvent#setAxisValue`）不受限制。

## 构建

```bash
# 在仓库根目录执行

# 1. 工具链（一次性，Gradle 8.13 + cmdline-tools，约 275MB 下载）
bash tools/install-toolchain.sh
bash tools/install-sdk.sh        # platform-tools + platforms;android-36 + build-tools;36.0.0

# 2. 编译（本地只在 tools/ 下有 gradle，没生成 wrapper jar）
W="$(cygpath -w "$PWD")"
GRADLE_USER_HOME="$W\\.gradle-home" \
GRADLE_OPTS="-Djava.io.tmpdir=$W\\tmp\\gradle" \
tools/gradle-8.13/bin/gradle assembleDebug --no-daemon
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

踩过的坑（下次直接照做）：

- **MSYS 路径不能直接喂给 JVM**：`$PWD` 是 `/c/Users/...`，Java 侧会解析成 `C:\c\Users\...` 并报 `Failed to create parent directory 'C:\c'`；也会让 `native-platform.dll` 加载失败。凡是要传给 Java 的路径（`GRADLE_USER_HOME`、`ANDROID_HOME`、`-Djava.io.tmpdir`）一律 `cygpath -w`。
- **sdkmanager 写 `C:\Users\<u>\.android\cache` 会被沙箱拒**（`AccessDeniedException` → `Failed to download any source lists!`）。必须设 `ANDROID_USER_HOME` 到工作区内，`ANDROID_SDK_HOME` 不够。
- **AGP 默认去 `~/.android/debug.keystore` 生成签名**，同样被沙箱拒（`AccessDeniedException: debug.keystore.lock`）。已改为工程内 `keystore/debug.keystore` + 自定义 `p0debug` signingConfig。
- **AGP 8.13 默认要 build-tools 35.0.0**，没装会报 `Failed to find Build Tools revision 35.0.0`；已在 `app/build.gradle.kts` 显式 `buildToolsVersion = "36.0.0"`，并关掉 `android.builder.sdkDownload`（自动下载会撞上面的 `.android` 缓存拒绝）。
- Gradle ↔ Kotlin daemon 偶发连不上（`Using fallback strategy: Compile without Kotlin daemon`），不影响编译。
- `adb devices` 会自己起 server 并占住管道；要后台跑必须 detached，否则命令被提升成 job。

## 构建状态（2026-12-04）

`BUILD SUCCESSFUL`，产物：

```
app/build/outputs/apk/debug/app-debug.apk   2.4MB
package: dev.recko.foldtouchpad   versionName 0.1.0-p0   compileSdk 36
merged manifest 内含 rikka.shizuku.ShizukuProvider
```

## P0 验证结果（2026-12-04，真机 Galaxy Z Fold8 Ultra / SM-F9760 / Android 17）

**通过。** 在本机 App 内点完 1→2→7→4→5 之后的关键读数：

```
UserService 已连接，远端 uid=2000（2000 = shell）
注入端状态: uid=2000 entry=InputManagerGlobal err=无
hover → (1128.0, 836.5) 已提交
click → (1128.0, 836.5) 已提交
目标按钮被点击，累计 1 次          ← 注入的点击真的落在目标按钮上
```

三条在 API 37 上必须知道的结论（详细记录见 [`docs/P0-验证记录.md`](docs/P0-验证记录.md)）：

1. **UserService 的类必须直接继承 AIDL 生成的 `Stub`**，不能写成 `android.app.Service` + `onBind`。Shizuku 的 starter 会把实例强转成 `IBinder`，写成 Service 会得到
   `java.lang.ClassCastException: ...TouchInjectorService cannot be cast to android.os.IBinder`，且只在 logcat 里可见（30s 后 `UserServiceRecord ... is not started`）。
2. **`InputManager.getInstance()` 在 Android 17 已被删除**。入口只认 `android.hardware.input.InputManagerGlobal.getInstance()`，其次是 `ServiceManager` → `IInputManager$Stub.asInterface`；`Injector` 已做三档降级。
3. `MotionEvent#setButtonState` / `#setAxisValue` 在 shell uid 下**可以反射调用**，不需要 `VMRuntime.setHiddenApiExemptions`。

hover 事件 `injectInputEvent` 返回 true，但 Activity 的 `dispatchGenericMotionEvent` 没观测到 hover 回调 —— 记为 P1 待解（自绘光标不依赖它，DeX 类 hover 高亮才依赖）。



## 真机验证步骤

1. 手机装 **Shizuku**（Play 商店或 GitHub），开发者选项里开「无线调试」，在 Shizuku 里配对并启动服务。
2. 装 APK：`sdk/platform-tools/adb.exe install -r app/build/outputs/apk/debug/app-debug.apk`
3. 打开 App，依次点：
   - **1. 请求 Shizuku 授权** → 系统弹窗允许；
   - **2. 绑定注入服务** → 日志出现 `UserService 已连接，远端 uid=2000`。**uid 必须是 2000**，若是 App 自己的 uid 说明 UserService 没被 shell 拉起，P0 即失败。
4. 点 **5. 注入点击到目标按钮**：
   - 通过 → 「测试目标按钮」计数器 +1，日志出现「目标按钮被点击」；
   - 失败 → 日志显示 `injectInputEvent 返回 false` 或异常（多半是权限/uid 问题）。
5. 点 **4. 注入 hover**：日志出现 `收到 hover (x, y)`，说明 generic motion 通道也通。

### 判定

| 现象 | 结论 |
| --- | --- |
| uid=2000 且注入点击生效 | P0 通过，进入 P1 |
| uid=2000 但注入返回 false | 权限或事件构造问题，继续调（大概率 `setButtonState` / displayId） |
| uid≠2000 | UserService 没起来，检查 Shizuku 版本与 `bindUserService` 调用方式 |
| 绑定就抛异常 | Shizuku API 版本不匹配，核对 `dev.rikka.shizuku:api` 版本 |

## P0 之后要修的事（已知）

- `Injector` 目前每个事件一次 binder 往返，P1 要换成本地采样 + 合帧，避免 120Hz 输入被 IPC 拖慢。
- 光标不会自己出现：注入绕过 InputReader 的 `PointerController`，系统不画指针。P2 必须自绘光标浮层。
- 注入坐标是**屏幕绝对坐标**，P2 需要按折叠态/展开态、`DisplayCutout`、多窗口做边界钳制。
- `MotionEvent#setAxisValue` / `setButtonState` 是反射调用，Android 18 若变动要有 fallback（P6）。

## CI 与发版（App 内更新的地基）

`.github/workflows/build.yml`：

- push 到 `main` → 只跑 `gradle assembleDebug` 验证能编译，产物作为 workflow artifact。
- 打 `v*` tag → 额外创建 GitHub Release，把 `app-debug.apk` 挂成 Release asset。这个 asset 的固定下载地址就是后续 App 内更新的拉取源。

```bash
git tag v0.1.0-p0 && git push origin v0.1.0-p0
```

## 签名（已固定，2026-12-04）

本地与 CI 用**同一把 key**，签名一致 → `adb install -r` 覆盖安装和「App 内更新」都成立。

| 项 | 值 |
| --- | --- |
| keystore | `keystore/foldtouchpad.jks`（本地，已在 .gitignore） |
| 别名 | `foldtouchpad`，RSA 4096，有效期 30 年 |
| 证书 | `CN=BeckChiang, O=fold-touchpad, C=CN` |
| SHA-256 | `71771ea58b2ab241d7b021d6db3dbd80bcac20042cbce0992167cef9929df4ca` |
| 口令来源 | `keystore/keystore.properties`（本地）／GitHub Secrets（CI） |

CI 侧 secrets 已配置：`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。
workflow 在 `Build debug APK` 之前把 keystore 还原到 `keystore/foldtouchpad.jks` 并写 `keystore.properties`；
没有 `KEYSTORE_BASE64` 时**直接失败**，不再退回临时 debug key（否则更新链路会悄悄坏掉）。
`app/build.gradle.kts` 读不到签名材料时同样退回 AGP 自动 debug key，仅用于没有 secrets 的本地试编。

升级已装旧签名的包必须先卸一次：`adb uninstall dev.recko.foldtouchpad`。

## 风险

- 三星 Auto Blocker 默认拦截侧载，安装前需在「设置 → 安全与应用」里临时放行；装完 App 会挂在「受限设置」里。
- 无线调试重启后必须重连，Shizuku 每次重启都要重新激活 —— 这是方案 B 的固有代价，产品里要做「未激活」引导页。

## 工具链现状（2026-12-04）

- JDK 17.0.21（Temurin）已装；Gradle / Android SDK 原本缺失，由 `tools/install-toolchain.sh` 补齐。
- 下载走 node fetch（沙箱内 curl 的 schannel 不可用），直连 7897 代理正常。
