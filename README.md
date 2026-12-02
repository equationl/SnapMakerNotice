# SnapMakerNotice

「U1 打印通知」是在 Android 手机上运行的 Snapmaker U1 监控应用。它通过局域网访问 Moonraker，可将打印事件发送到配对的 QQ 私聊。

- 查看任务进度、打印历史、仓温、喷头温度和风扇状态。
- 在手机上暂停或恢复打印、控制仓灯和调节可控风扇。
- 后台监听打印、离线和恢复事件，按自动化规则发送 QQ 消息、播放本机提示音或控制打印机。

## 快速开始

准备一台 Android 8.0（API 26）或更新版本的手机，并让它与 Snapmaker U1 接入同一局域网。按下文构建并安装 APK。[从源码构建](#从源码构建)

1. **连接打印机。** 打开「设置 → 打印机连接」。用你自己的 Fluidd 地址替换预填值，或点「扫描局域网」并从结果中选中打印机。启用了 Moonraker 认证时填入 API Key。点「检查连接」，看到「连接正常」后点「保存」。
2. **配对 QQ（可选）。** 打开「设置 → QQ 通知 → 扫码配对」，用负责收通知的 QQ 扫码并按腾讯页面提示操作。已有机器人时，可用「手动填写凭据」输入 AppID、AppSecret 和收件人 OpenID。
3. **确认 QQ 投递。** 在收件 QQ 的机器人资料卡允许主动发送。回到 App 点「发送测试通知」，确认对应私聊收到「【U1】QQ 主动通知测试」。
4. **开启后台监听。** 在工作台点「开启」，或到设置打开「后台监听」，按系统提示允许通知。开启后可从常驻通知返回 App。小米手机可从「设置 → 系统后台权限」进入应用信息，设置自启动和后台省电策略。

详细功能、指令格式和问题排查见[使用指南](docs/usage.md)。

## 从源码构建

在 Android Studio 中打开仓库根目录。将 Gradle JDK 设为 17，并通过 SDK Manager 安装以下组件。

- Android SDK Platform 35
- Android NDK 28.2.13676358
- CMake 3.31.5

Gradle Wrapper 会使用项目指定的 Gradle 8.9，原生构建会下载固定版本的 llama.cpp。首次构建需要联网获取依赖。[原生构建配置](app/src/main/cpp/CMakeLists.txt)

在仓库根目录运行以下命令。

```sh
./gradlew :app:assembleRelease :app:testReleaseUnitTest
```

Windows PowerShell 使用以下命令。

```powershell
.\gradlew.bat :app:assembleRelease :app:testReleaseUnitTest
```

| 构建输出 | 路径 |
| --- | --- |
| 可安装的 APK | `app/build/outputs/apk/release/app-release.apk` |
| 单元测试报告 | `app/build/reports/tests/testReleaseUnitTest/index.html` |

构建完成后，将 APK 拷到手机，用文件管理器打开并按系统提示安装。

Debug 和 Release 共用仓库中的 `.signing/debug.keystore`。证书 SHA-256 指纹为 `eaa5cde57389014e2905b324c1834c8012e30beb5b999d9159b661e294f0ecce`。覆盖安装时需满足 Android 对包名、签名和版本的要求。

## 依赖与素材

- 打印机接入使用 Moonraker 的 HTTP API 和 WebSocket。[Moonraker API 文档](https://moonraker.readthedocs.io/en/latest/external_api/introduction/)
- QQ 消息收发和扫码配对使用腾讯官方服务。[腾讯 QQ 机器人 SDK](https://github.com/tencent-connect/qqbot-agent-sdk)
- 端侧推理使用 llama.cpp，APK 附带其 MIT 许可文本。[llama.cpp 许可](app/src/main/assets/licenses/llama.cpp-MIT.txt)
- 完工提示音使用 Bambu Studio 的 A1 mini 结束谱面（AGPL-3.0），由项目中的脚本合成为 WAV。[来源说明](app/src/main/assets/licenses/BambuStudio-finish-melody.txt) · [上游许可文本](app/src/main/assets/licenses/BambuStudio-AGPL-3.0.txt) · [谱面与渲染脚本](audio/)
