# lgtv-hdmi-keypad

[![build](https://github.com/ModerRAS/lgtv-hdmi-keypad/actions/workflows/build.yml/badge.svg)](https://github.com/ModerRAS/lgtv-hdmi-keypad/actions/workflows/build.yml)

> 跑在 Android TV 盒子上的小应用：按遥控器 **1 / 2 / 3 / 4**，把 **LG（webOS）电视**切到 **HDMI 1 / 2 / 3 / 4**。

![icon](docs/icon.png)

## 为什么需要它

盒子占着电视的一个 HDMI 口。想切到别的输入（比如 PC、游戏机），本来得去摸电视遥控器。
这个 App 让盒子直接对电视发指令——**按数字键就切**，不用起身找遥控器。

## 兼容性

| | |
| --- | --- |
| 电视 | LG webOS 2.0 及以上（本项目在 **webOS 25 / OLED G5** 上验证） |
| 运行环境 | 任意 Android 5.0+ 的电视盒子 / Android TV，只要遥控器能发出数字键 1–4 的按键事件 |
| 验证组合 | 芝杜 Z9X 8K（Android 11）+ LG OLED77G5PCA —— **只是测试环境，App 与盒子品牌无关** |

## 它怎么工作

LG 电视的本地控制接口叫 **SSAP**：一条 WebSocket + JSON，端口 `3001`（TLS）或 `3000`（明文）。

```text
wss://<tv>:3001
  → {"type":"register", "payload":{manifest…, client-key}}   # 配对，电视上点一次「允许」
  ← {"type":"registered", "payload":{"client-key":"…"}}     # 之后复用这把钥匙
  → {"type":"request", "uri":"ssap://tv/switchInput", "payload":{"inputId":"HDMI_3"}}
  ← {"type":"response", "payload":{"returnValue":true}}
```

发的是 `getExternalInputList` / `getForegroundAppInfo` 查状态，`tv/switchInput` 切输入。

## 按键

| 键 | 作用 |
| --- | --- |
| `1` `2` `3` `4` | 切到 HDMI 1/2/3/4 |
| `0` | 查电视当前在哪个输入 |
| `8` | SSDP 搜索局域网里的 LG 电视 |
| `9` | 配对（电视上按「允许此设备控制电视」） |
| `返回` | 退出 |

## 编译（不需要 Gradle）

只用 JDK + Android SDK 的 build-tools 直接出包：

```powershell
powershell -ExecutionPolicy Bypass -File tools\build-apk.ps1
# 自定义 SDK 路径：-Sdk "D:\Android\Sdk"

adb install -r build\lgtv-hdmi.apk
```

依赖：JDK 11+、Android SDK（`build-tools` 里的 aapt2 / d8 / zipalign / apksigner，`platforms/android-35`）。
脚本会自己生成 debug keystore（`tools\debug.jks`，已在 .gitignore 里）。

也可以把 `app/src` 拖进 Android Studio 当源码模块用，但仓库里没有 Gradle 脚手架——这是故意的，整套构建只有一个 PowerShell 脚本，读得完。

## 首次使用

1. 打开 App（黑底那页，标题下面会显示电视地址）
2. 没地址就按 `8` 让它自己 SSDP 找一台；也可以用 adb 直接注入：
   ```bash
   adb shell am start -n com.moderras.lgtvhdmi/.MainActivity --es ip 192.168.1.50
   ```
3. 按 `9` 配对，电视上点「允许此设备控制电视」
4. 之后按 `1`–`4` 就直接切

## 已知限制（很重要）

- **必须在前台**：Android 上只有当前前台应用能收到遥控器的数字键，后台进程拿不到（除非 root）。
- **每个新会话都要点一次确认**：LG 只对自家签名的应用免询问；第三方客户端的「同意」只对该次会话有效。
  业界流传的「LG 测试签名」（`com.lge.test`）在 webOS 25 上已被拉黑，带上反而报 `403 blacklisted certificate`。
  所以：电视待机、盒子重启、App 被杀之后再连，都会再问一次。程序层面已经做到「一条会话 + 20 秒保活」，把弹窗压到最少。
- **授权超时会给足 90 秒**：屏幕上在 2 秒后会提示你「电视上弹了授权框」。
- **IP 会变**：电视走 DHCP 时地址可能换。App 连不上会自动 SSDP 重找并写回；根治办法是路由器按 MAC 绑静态 IP。

## 图标

简笔画风格的图标和 Android TV banner 是脚本画的（线条抖动由算法生成，不是素材）：

```powershell
python tools\make-icon.py
```

改线宽、抖动幅度、高亮哪个数字都在脚本顶部的常量里。

## 目录

```text
app/src/main/            AndroidManifest + 3 个 Java 源文件 + 图标资源
  java/com/moderras/lgtvhdmi/
    MainActivity.java    界面与按键处理
    Ssap.java            SSAP 客户端（配对 / 切输入 / SSDP 发现 / 保活）
tools/build-apk.ps1      不依赖 Gradle 的打包脚本
tools/make-icon.py       图标与 banner 生成
docs/                    预览图
```

## 许可

MIT
