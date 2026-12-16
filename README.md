# 我的收纳

个人安卓收纳本，支持 Android 8.0 及以上。页面设计见 [Figma 安卓界面](https://www.figma.com/design/iUEDiS0bs6g6apjXGNJ80w)。

## 安装和使用

将 `dist/Shouna.apk` 传到手机上，从文件管理器打开安装。更新时安装同一签名、相同包名的新 APK。卸载会清除本机数据，请先导出备份。

- **我的收纳**：依次添加房间、区域和箱子。进入箱子点「编辑内容」，选择已有名称或输入多个新名称，一次保存。输入名称或勾选物品后可点「加照片」，拍照或从相册选择。搜索结果和箱内清单会显示照片缩略图。箱内点「移动」可移动单类物品，「移动箱子」可连同内容搬到另一个区域。
- **AI 整理**：在「设置」填写兼容 OpenAI 协议的 HTTPS 基础地址（含服务商要求的版本前缀，例如 `https://你的服务域名/v1`）、API Key、识图和生图模型名。地址后无需附加操作路径，可分别配置生图地址和密钥。保存后可用内置样图分别测试两种能力，调用可能产生服务费用。
- 拍照或从相册选图，点击「分析照片」，核对并修改每项建议，再点「生成整理预览」。识图使用 `chat/completions` 并传入图片，生图使用 `images/edits` 上传原照片。只支持聊天或文生图的服务无法完成原图编辑。当前照片、建议和预览自动保存在本机，下次选择新照片会替换上一次方案。
- **设置 → 备份与恢复**：导出含物品照片的 ZIP 备份 到手机或电脑，恢复时确认替换当前记录。也可恢复早期版本的 JSON 备份。

## 构建与签名

Windows PowerShell 使用 JDK 17、Android SDK 35 和 Gradle Wrapper。将 `JAVA_HOME` 和 `ANDROID_HOME` 指向相应安装目录，运行 `powershell -NoProfile -ExecutionPolicy RemoteSigned -File .\build-apk.ps1`。脚本也支持本项目内已经准备好的 `.toolchain`。加上 `-WithDeviceTests` 可同时构建真机测试包，覆盖移动箱子、备份恢复失败回滚和 AI 请求格式。发布新版本时提高 app 模块的 versionCode。

脚本首次运行时在 `.signing` 生成专用签名密钥，当前 Windows 用户通过 DPAPI 保存密码。保管好目录；跨电脑构建需要备份密钥及其原始密码（DPAPI 密文只能在原 Windows 帐号及环境解密）。切勿把签名文件、密码或 AI 密钥放进版本库。也可在 Android Studio 中使用同一签名密钥生成 APK。
