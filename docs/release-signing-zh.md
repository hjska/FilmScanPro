# FilmScan Pro Release 签名说明

> 当前版本：v1.3.2（versionCode 9）  
> 签名算法：RSA 4096，PKCS12 keystore  
> Key alias：`filmscan`  
> 证书 SHA-256：`20:6C:33:61:85:57:B7:C7:D5:80:FB:A9:C5:E6:05:B5:63:C9:55:5D:DD:BC:8F:25:9F:14:D6:47:42:BE:8A:17`

## 为什么要固定 release 签名

Android 更新安装时会检查签名。同一个包名、不同签名的 APK 不能覆盖安装，只能卸载后重装。使用一把固定、安全保存的 release 密钥后，以后版本才能一直覆盖升级。

- debug 签名只适合本机测试。
- release 密钥和密码**不能提交到 GitHub**，也不要上传到 release 附件或聊天工具。
- 密钥一旦丢失，已经安装的用户以后无法覆盖升级，只能卸载重装；需要做多份离线备份。

## keystore 和配置

推荐把 keystore 和密码放在仓库之外，例如：

```text
D:\FilmScanKeys\
  filmscan-release.jks
  keystore.properties
```

生成 key（示例，不要把命令输出里的密码发到公开地方）：

```powershell
$env:FILMSCAN_KEYPASS = '<YourStrongPassword>'
keytool -genkeypair -v -keystore D:\FilmScanKeys\filmscan-release.jks `
  -alias filmscan -keyalg RSA -keysize 4096 -validity 10000 `
  -storetype PKCS12 `
  -dname "CN=FilmScan Pro, OU=FilmScan Pro, O=FilmScan Pro, C=CN" `
  -storepass:env FILMSCAN_KEYPASS -keypass:env FILMSCAN_KEYPASS -noprompt
```

`keystore.properties` 格式：

```properties
storeFile=D:/FilmScanKeys/filmscan-release.jks
storePassword=<YourStrongPassword>
keyAlias=filmscan
keyPassword=<YourStrongPassword>
```

模板在 [android/keystore.properties.example](../android/keystore.properties.example)。

Gradle 读取顺序：

1. 环境变量 `FILMSCAN_KEYSTORE_PROPERTIES` 指向的文件；
2. 否则使用 `android/keystore.properties`（已在 `.gitignore` 中）。

## 构建

```powershell
cd android
$env:FILMSCAN_KEYSTORE_PROPERTIES = 'D:\FilmScanKeys\keystore.properties'
.\gradlew.bat assembleRelease
```

输出：

```text
android/app/build/outputs/apk/release/app-release.apk
```

如果没有配置签名，Gradle 会产出未签名 release 包；不要把这个包当作正式发布。

## 验证

```powershell
apksigner verify --verbose --print-certs <path-to-apk>
```

应有且只有 1 个 signer，DN 为 `CN=FilmScan Pro, OU=FilmScan Pro, O=FilmScan Pro, C=CN`，SHA-256 与本文顶部一致。

也可以在设备上验证覆盖升级：

```powershell
adb install -r <new-release.apk>
```

同一把密钥签出的新版本应当可以直接覆盖安装。

## 从 debug 版迁移

从旧的 debug 签名 APK 切到 release 签名 APK 时，必须卸载一次旧版：

```powershell
adb uninstall com.filmscan.pro
adb install <release.apk>
```

卸载会清除 App 内设置（色罩、校准、格式、镜头等），但 `Pictures/FilmScan/` 里的照片不会丢。之后只要一直用同一把 release 密钥，后续版本都可以直接覆盖升级。

## 发布前检查

- `versionCode` 每次发布递增，`versionName` 同步更新。
- 不要把 `.jks`、`.keystore`、`.p12`、`keystore.properties`、`signing.properties` 或密码提交到 Git。
- APK 通过 GitHub Releases 发布；`.gitignore` 已忽略 `output/` 和 `*.apk`。
- 备份密钥和密码到离线位置，并确认备份能打开。
- 发布前重新验证：启动、预览、拍照、JPG/RAW/J+R 保存、裁切/透视、旋转。
