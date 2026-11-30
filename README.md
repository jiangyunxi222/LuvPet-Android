# LuvPet Android

适用于 Android 11 及以上版本，使用系统提供的 Android System WebView。

[下载 LuvPet 1.0.2 正式 APK](https://github.com/jiangyunxi222/LuvPet-Android/releases/tag/LovePet_Android_V1.0.2) · [LuvPet Windows](https://github.com/jiangyunxi222/LuvPet-Windows)

[使用指南与技术架构](PRODUCT_ARCHITECTURE.html) · [开发日志](DEVELOPMENT_LOG.md)

手机角色库收录 [Garupa 的 47 个单角色包](https://github.com/jiangyunxi222/GarupaLive2D-Mobile) 和 [OurNotes 的 44 个单角色包](https://github.com/jiangyunxi222/OurNotesLive2D-Mobile)。制作或转换可使用 [LuvPetTool](https://github.com/jiangyunxi222/LuvPetTool)。

- 导入 ViewerEX 的 WPK、LPK 和模型 JSON。模型 JSON 及带配套 `config.json` 的工坊 LPK 通过目录授权读取配套素材。
- 从导入页或模型记录打开「创意工坊」，按角色或乐队搜索 Garupa 和 OurNotes。点「下载」进入「已导入的模型」查看进度，完成后自动导入并设为当前模型。[Garupa 封面介绍](https://github.com/jiangyunxi222/GarupaLive2D-Workshop/blob/main/workshop/SHOWCASE.md) · [OurNotes 封面介绍](https://github.com/jiangyunxi222/OurNotesLive2D-Workshop/blob/main/workshop/SHOWCASE.md)
- 模型记录提供「通用底包」和「带 LuvPet 配置」两种导出。工坊 WPK 导出为 WPK，其他模型导出为标准 LPK。配置版可携带收藏、衣装选择、演出组、上传语音和已保存的壁纸。工坊 WPK 的原生模型、封面与 `config.json` 原样保留。`LovePetConfig/` 校验失败时，安卓仍会载入完整的原生模型与交互。[角色包协议](https://github.com/jiangyunxi222/LuvPetTool/blob/main/PROTOCOL.md)
- APK 内置经典 Cubism 2 和 Cubism 3 及以上模型所需的 Live2D 运行库，首次导入也支持离线渲染。
- 点「显示桌宠」并授予浮窗权限，即可拖动角色、双指缩放。完整角色包用腿部触控区打开菜单，创意工坊 WPK 和 ViewerEX LPK 支持可识别的包内触控。「关闭菜单」只收起菜单。可在控制台或桌宠菜单退出桌宠。
- 在应用内「设置」可选择「浮于应用上层」或「在主屏幕显示」。后者需要系统的使用情况访问权限，打开其他应用时隐藏桌宠，回到主屏幕后恢复。
- 「设置 → 权限配置」可查看悬浮窗、使用情况访问和动态壁纸的状态，返回应用后自动更新。动态壁纸通过系统确认。如果系统确认后仍显示旧壁纸，可从这里打开应用信息，检查系统是否提供「动态壁纸服务」权限。
- 使用设置中的「纯享模式」开关，或双击角色预览的空白背景，可在角色控制和全屏纯享之间切换。
- 「快捷菜单」控制 LuvPet 菜单。工坊模型可用预览、桌宠或壁纸上的「⋯」打开 LuvPet 菜单。「角色菜单」独立控制模型包自己的菜单，点模型作者指定的区域即可打开。壁纸上的「⋯」在闲置时淡出，轻点屏幕右侧中央可再次显示。
- 「设置 → 主题配色」提供 12 套主题，可调整软件的按钮、卡片和设置界面。
- 「互动收藏」将角色触控触发的动作、表情、换装和语音限制在收藏内容内。
- 桌宠浮窗按当前姿态的角色轮廓和可见控件裁切。旋转和缩放期间保留空间，最后松手约半秒后收紧。向上或向下贴边可隐藏约 80% 的模型高度，并留出可拖回的区域。三指旋转后可接续双指缩放和单指拖动。双指或三指双击均可复位，关闭桌宠再开启也会恢复默认位置、大小和角度。
- 在「设置 → 壁纸设置」组合背景、Live2D 和特效。「添加图片」和「添加视频」分别打开系统相册的图片及视频选择器。支持 PNG、JPG、WebP 和静音循环的 MP4，可调整图层顺序、显示、位置、大小和透明度。
- 默认使用原来角色预览的浅粉背景，固定保留在最底层，不能隐藏、删除或移走。添加图片或视频即可覆盖。删除自己的背景后，自动露出默认背景。
- 点「＋ 特效」选择 12 种特效：星光、流星、星座、落樱、落雪、细雨、萤火、蝴蝶、泡泡、彩纸、柔光、音符。每行 4 个、共 3 行，可多层叠加。「素材特效」「图层排序」「图层调整」可分别收起。
- 特效由 [tsParticles](https://github.com/tsparticles/tsparticles) 3.9.1 Slim 驱动，使用普通 Canvas 以兼容更多 Android WebView，随 APK 离线提供，限制为 30 FPS，画面不可见时暂停。
- 编辑画面中，选中图层后可单指拖动、双指缩放，松手自动保存；也可用滑杆微调。默认打底背景固定，不参与拖动。
- 壁纸编辑器底部的「应用壁纸」会保存场景并直接发起系统应用确认；当前已使用本应用壁纸时直接更新场景。权限配置根据系统返回的授权状态显示「已开启」或「未开启」。所有机型优先尝试直接预览，仅在系统限制更换壁纸或预览确实未打开时回退到动态壁纸列表。预览旁的设置入口会尝试打开系统权限管理，找不到专用入口时会提示，并提供「系统壁纸」和「应用设置」。应用成功提示等待应用内模型首帧就绪后显示，同一次应用只提示一次。点「退出壁纸」后再选择要恢复的壁纸，可从相册选图，或使用系统或已保存的壁纸。
- 壁纸显示在桌面图标下方，并使用桌面发送的空白处点击触发互动。装饰与特效图层穿透触控，素材和设置保存在本机。
- 「更换模型」可从本机导入记录中切换模型，也可导入或删除。编辑器的「壁纸配置」可以保存带预览图的图层组合，之后继续使用。删除单条记录需要确认，其他配置引用的素材会保留。

## 构建调试 APK

准备 JDK 17 或更新版本、Android SDK Platform 35、Build Tools 35.0.0，以及获授权的 `live2d.min.js` 和 `live2dcubismcore.min.js`。通过 `-Live2DRuntime` 或 `LOVEPET_LIVE2D_RUNTIME` 提供文件所在目录。构建脚本按固定 SHA-256 校验运行库后打进 APK。

```powershell
pwsh -File ./build.ps1 -Sdk 'D:\Android\Sdk' -Jdk 'D:\Java\jdk-17' -Live2DRuntime 'D:\Live2D\runtime'
adb install -r dist/LuvPet-debug.apk
```

本地签名密钥位于 `build/debug/debug.keystore`，用于后续覆盖安装同一个调试包。角色素材通过模型包导入。分发内置运行库的 APK 适用 [Live2D 发布许可](https://www.live2d.com/en/sdk/license/)。

启用 Spine 渲染时，在构建命令追加 `-SpineRuntime <目录>`。将 `pixi-spine` 4.0.6 的 `dist/pixi-spine.js` 和 `SPINE-LICENSE` 放在该目录同一级。这个运行库支持 Spine 3.7 JSON，以及 3.8、4.0、4.1 的 JSON 和二进制骨骼。也可提供 `@pixi-spine/all-3.8` 4.0.6 的 `pixi-spine-3.8.js` 和许可文件，用于仅支持 3.8 的构建。调试构建复用原有签名，可覆盖安装普通调试版。[Pixi Spine](https://github.com/pixijs-userland/spine)

### 正式 APK

用正式密钥和签名轮换证明构建，口令通过环境变量 `LUVPET_ANDROID_KEYSTORE_PASS` 注入。正式包关闭应用与 WebView 调试。

```powershell
pwsh -File ./build.ps1 -ReleaseKeystore 'D:\signing\release.p12' -SigningLineage 'D:\signing\lineage.bin' -Live2DRuntime 'D:\Live2D\runtime'
```

正式包输出到 `dist/LuvPet.apk`。LuvPet 的显示版本为 1.0.2，Android 内部版本号为 15。沿用现有应用 ID 和签名轮换证明，支持覆盖升级。

tsParticles 使用 MIT 许可证，完整声明位于 `vendor/tsparticles-LICENSE.txt`，依赖来源与校验值位于 `vendor/tsparticles-sources.json`，均随 APK 一并打包。其他依赖见 [第三方声明](THIRD_PARTY_NOTICES.txt)。
