# FilmScan Pro

FilmScan Pro 是一个开源的 Android 底片扫描应用。它通过 OpenGL 实时处理相机预览，直接从相机拍摄全分辨率照片，并在保存前提供调色、裁切/透视校正和对比功能。

当前版本：`v1.3.2`（`versionCode 9`），固定 release 签名，纯拍照扫描，无视频功能。

## 功能

- 实时负片预览，一键切换原片/滤镜。
- 主摄/长焦切换，点击对焦，AE/AWB 锁定。
- 拍照后确认再保存；支持 `JPG`、`RAW`（仅 DNG）和 `J+R` 双格式。
- 确认页：手动四角裁切/透视校正、旋转、调色、按住对比原片、缩放/平移、RGB 直方图。
- 手动四角裁切支持 `原比例 / 3:2 / 4:3` 输出，全分辨率导出。
- 实时 `3:2` / `4:3` 构图框（横、竖版本）。
- 片基（Mask）采样、灰卡/白卡快速校准、标准/柔和/黑白预设。
- `JPG` 默认；拍摄格式、镜头、调色参数、Mask、校准和构图框会记住。
- DNG 为相机原始文件，不受应用内旋转、裁切、调色、校准和预设影响。

## 下载与安装

- Release 签名 APK 通过 GitHub Releases 发布。
- 最低支持 Android 10（API 29）。
- 首次打开需授予相机权限。
- 从旧的 debug 签名版本切换时，需要卸载旧版一次；之后同一固定 release 密钥的版本可以直接覆盖升级。
- 仓库不包含 release keystore 和签名密码；下载 APK 后可用 `apksigner` 校验签名。

## 快速使用

1. 把底片放在均匀背光上，固定手机并对焦。
2. 打开“滤镜”，对准空白片基点“采集色罩”。
3. 灯光稳定时点“锁定”锁定曝光和白平衡。
4. 需要时用“校准”或预设微调颜色。
5. 选择 `JPG` / `RAW` / `J+R`，单击快门拍照。
6. 确认页可旋转、裁切/透视、调参、对比；确认后保存。

完整按钮说明和常见问题见 [使用说明书](docs/manual-zh.md)。

## 构建

工程位于 `android/`，已包含 Gradle Wrapper。需要 JDK 17、Android SDK Platform 35、Android SDK Build-Tools 35.0.0。

调试构建：

```powershell
cd android
$env:JAVA_HOME = '<JDK 17 路径>'
$env:ANDROID_HOME = '<Android SDK 路径>'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\gradlew.bat assembleDebug
```

Release 构建需要仓库外的 release keystore：

```powershell
$env:FILMSCAN_KEYSTORE_PROPERTIES = '<keystore.properties 路径>'
.\gradlew.bat assembleRelease
```

签名配置模板见 [keystore.properties.example](android/keystore.properties.example)，详细步骤见 [Release 签名说明](docs/release-signing-zh.md)。

单元测试：

```powershell
.\gradlew.bat testDebugUnitTest
```

## Release 签名

- 固定的 release keystore 和密码保存在仓库之外；仓库不包含密钥材料。
- Gradle 优先读取 `FILMSCAN_KEYSTORE_PROPERTIES` 环境变量，否则读取 `android/keystore.properties`（已被 Git 忽略）。
- 发布用 APK 和 keystore 不应提交到源码仓库；APK 请上传到 GitHub Releases。
- 当前 release 证书 SHA-256：

```text
20:6C:33:61:85:57:B7:C7:D5:80:FB:A9:C5:E6:05:B5:63:C9:55:5D:DD:BC:8F:25:9F:14:D6:47:42:BE:8A:17
```

## 开源协议

本项目采用 **MIT License**，详见 [LICENSE](LICENSE)。第三方依赖和参考项目见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 文档

- [使用说明书](docs/manual-zh.md)
- [Release 签名说明](docs/release-signing-zh.md)
- [更新记录](CHANGELOG.md)
- [第三方声明](THIRD_PARTY_NOTICES.md)
