# VNT Android

VNT 的 Android 客户端，基于 VNT 2.0.13 核心，通过系统 VPN 接入虚拟局域网。应用名 `VNT`，包名 `com.w2018.vnt.android`，支持 Android 8.0+。

## 核心能力

- 多配置管理：新建、编辑、复制、删除、设为当前，支持 `vnt2://join/2/…` 订阅拉取
- 组网控制：启动 / 停止 / 重连；双进程架构，组网运行在独立 `:vpn` 进程
- 连接保活：唤醒锁 + 看门狗，掉线后按 20 / 40 / 80 / 120 秒退避自动重连
- 省电模式：采样 1 秒 → 5 秒，熄屏释放唤醒锁，亮屏或充电恢复
- 开机自启、启动后自动连接
- 节点列表与详情：RTT、丢包率、连接方式、流量、加密、NAT、广播子网
- 服务器、路由表、NAT 与监听地址查看，IP 长按复制
- 流量统计：实时网速曲线、本次 / 今日 / 累计、近 7 天、按节点 / 链路汇总
- 日志持久化与清空、常驻通知（含重连 / 停止）、深色 / 浅色 / 跟随系统主题、应用内更新

## 来源

- 上游核心：[vnt-dev/vnt](https://github.com/vnt-dev/vnt) 2.0.13
- 原生库：`app/src/main/jniLibs/arm64-v8a/libvnt_jni.so`（预构建，仓库不含 Rust 源码）
- JNI 接口封装：`app/src/main/java/com/vnt/`
- 本仓库：<https://github.com/w2018/VNT-Android>

## 构建

需要 JDK 17 与 Android SDK（compileSdk 35），无需 Rust 工具链。

```bash
./gradlew assembleDebug     # Windows 使用 gradlew.bat
./gradlew assembleRelease   # R8 压缩与资源裁剪
```

GitHub Actions 在 `main` 分支提交和 PR 时构建 Debug / Release APK；推送 `v*` 标签时创建 GitHub Release 并上传 `app-release_vX.Y.Z.apk`。发布签名通过本地 `keystore.properties` 或仓库 Secrets 注入。

## 协议

[Apache License 2.0](LICENSE)，与上游 VNT 一致。