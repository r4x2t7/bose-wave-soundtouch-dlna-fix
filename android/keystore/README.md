# WaveTouch APK 签名密钥库

- 文件：`wavetouch.keystore`
- 别名（alias）：`wavetouch`
- 密码（storepass / keypass）：`wavetouch123`
- 说明：为了让你从 v1.2.0 以后编译的 APK 都能直接覆盖安装而无需卸载，跨平台构建脚本 `android/build_apk.py` 会优先使用本目录下的密钥库。
