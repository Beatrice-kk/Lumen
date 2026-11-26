# Lumen CN（项目名称草案）

Lumen CN 是基于开源 Lumen 和 lumen-ai 的 Android 相册版本，面向简体中文用户。它保留原有查看器和相册管理，以本地照片、端侧处理和易懂的中文设置为主。核心功能可免账号、免广告、免订阅使用。[Lumen](https://github.com/subhashhhhhh/Lumen) · [lumen-ai](https://github.com/subhashhhhhh/lumen-ai)

## 功能与验证状态

| 功能 | 当前状态 |
| --- | --- |
| 图库、照片视频查看、相册、隐藏媒体、智能搜索、OCR、人物聚类和主体抠图 | 继承自 Lumen 与 lumen-ai。 |
| 下载源与模型导入 | Lumen CN 增加官方源、HF Mirror、自定义 HTTPS 源、前台下载及文件或 ZIP 导入。魅族 21 Pro 已通过本地导入及断网搜索和人物功能的阶段验收。 |
| Android 实况照片 | 直接播放支持的内嵌视频 JPEG。人物和猫的实况样本已通过自动播放、背景长按和抠图仲裁的真机验收。 |
| EXIF、GPS 与地图 | 已通过受控 JPEG、实况、视频元数据和权限条件的自动化验证。支持离线中文省市区县、地图相册、分组缩略图和可选在线底图。魅族对照验收待完成。 |
| 中文照片内容搜索 | 精准档使用现有 SigLIP 2。桌面固定照片集完成中英文对照，移动端效果待同集复测。 |
| 人物聚类 | 沿用原版算法。公开样本桌面评估记录侧脸、弱光、合照、远脸和跨拍摄年份表现。结果随模型和样本而异。 |

## 安装测试版

支持 Android 11 及以上。内部测试使用验签后的 Debug APK，应用包名为 `com.subhashh.lumen.debug`，可以和官方版 `com.subhashh.lumen` 共存。覆盖更新测试版需使用相同的签名。可在手机上打开 APK 安装，也可连接已授权 USB 调试的设备并运行 `adb install -r app-debug.apk`。

## 下载和离线导入模型

1. 在「设置 → 智能功能」选择所需功能和模型档位。联网下载可使用 Hugging Face 官方源、HF Mirror 或兼容相同仓库路径及版本的自定义 HTTPS 镜像。「在 Lumen 前台直接下载」适合系统任务等待较久时使用。
2. 手头已有模型时，点「导入模型文件」。系统选择器支持单选、多选和 ZIP。使用模型清单的原文件名及固定版本，可以分批导入。
3. 快速人脸需要 `yunet.onnx` 与 `edgeface_s.onnx`。快速搜索需要 `visual_int8.onnx`、`textual_int8.onnx`、`vocab.json` 和 `merges.txt`。精准档可能使用针对手机芯片编译的视觉或人脸文件。
4. 查看校验结果。模型只有在所需文件齐备并通过长度与 SHA-256 校验后才会就绪。之后按现有索引设置开始处理，可在离线状态使用已准备好的模型。

## 实况、拍摄信息与地点

- 打开带实况标识的照片，停稳后自动静音播放一次。长按背景或留白可以重播，松手恢复静态。长按命中的主体进入原有抠图，右下播放键也可触发播放。
- 在「设置 → 照片与视频 → 实况照片」分别控制自动播放与手动声音。
- 查看照片时向上滑动或打开详情，读取手机授予访问的拍摄参数和 GPS。简体中文界面优先从本地行政区多边形查找地名。
- 从「精选集 → 地点」点击「扫描拍摄位置」，即可给当前可见图库建立位置缓存。在地图上缩放可调整分组，点分组缩略图查看该区域素材，再打开原有查看器。
- 「设置 → 照片与视频 → 在线地图」可开启 OpenFreeMap 底图。关闭时仍可查看地名、坐标与基于 Natural Earth 海陆轮廓的离线地图相册。

## 搜索和隐私

直接输入说明、识别到的文字、文件名或人物名称，可使用相应本地匹配。用中文按照片内容搜索时使用精准档。各档位使用不同的图文编码空间，切换后需要按该档位建立索引。

相册、文字识别、搜索、人脸聚类及抠图在本机运行。位置扫描由用户主动发起，读取当前可见图库并在本机缓存。在线地图开启后，OpenFreeMap 可通过图块请求推断正在查看的区域。模型下载会连接所选源。

## 当前限制与路线图

- 实况播放已实测 Flyme 生成的 Android Motion Photo JPEG。配对 MOV、HEIC 和其他私有格式仍需具体样本验证。
- 离线中文行政区数据按来源版本更新。简化边界和历史调整可能影响交界处或新设区县，详情仍保留坐标。在线地图在不同国内网络的稳定性需要实测。
- 中文复合描述、跨年份人脸匹配及远距离小人脸仍有漏检或误报。评估用法、样本和指标见 [桌面基准说明](tools/eval/README.md)。
- 接下来的项目验收覆盖真实图库权限、地图交互、端侧中文搜索和普通相册回归。正式名称、包名、图标、签名和发布渠道在对外发布前确定。

## 署名与许可证

感谢 [Subhash Gottumukkala 和 Lumen 贡献者](https://github.com/subhashhhhhh/Lumen) 提供相册基础与端侧 AI。应用和 AI 源码沿用 Apache 2.0。模型权重、地图数据和第三方组件各有许可。OpenCLIP、SigLIP 2、YuNet、EdgeFace 等模型请查看实际下载版本的模型卡及对应条款。EdgeFace 权重来源标注 CC BY-NC-SA 4.0。离线地名及底图数据许可见 [NOTICE](NOTICE) 与 [数据来源](tools/places/README.md)，完整组件署名也可在应用「设置 → 关于 → 许可证」查看。

## English overview

Lumen CN is a Simplified Chinese adaptation of the open-source Lumen Android photo gallery by Subhash Gottumukkala and its contributors. It retains Lumen's local AI and media viewer, and adds offline model import, Android Motion Photo playback, local Chinese place lookup and a user-initiated map gallery. Accurate search uses the existing on-device SigLIP 2 model. Current builds are local Debug builds for testing alongside the upstream app.
