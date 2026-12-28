# AI.js Pro 三引擎图文手册

手机打开「文档 → 三引擎 API 文档」，先选引擎，再点「动手实践」。电脑可以用浏览器打开[手册首页](../../apps/app/src/main/assets/docs/api-reference.html)。从仓库网页直接查看 Markdown 时，选择下表中的教程。

| 引擎 | 第一段脚本和另外七个练习 | 适合从哪里开始 |
| --- | --- | --- |
| Rhino | [Rhino 脚本实战](API_START_RHINO.md) | 已有 XML 界面、控件和传统脚本 |
| QuickJS | [QuickJS 脚本实战](API_START_QUICKJS.md) | 轻量脚本、对象和回调 |
| Node.js | [Node.js 脚本实战](API_START_NODEJS.md) | CommonJS 模块、异步操作和原生界面 |

![计数器界面示意](../../apps/app/src/main/assets/docs/images/guide-counter.svg)

切到另一个引擎时，可以在同一练习里对照写法。复制时保留开头的引擎声明以及加载模块的语句。遇到权限提示，请先确认脚本用途。

## 从问题找到接口

| 我想做什么 | 搜索或阅读 |
| --- | --- |
| 用按钮更新计数 | 搜「制作点击计数器」，比较三个引擎取控件和绑定点击的写法 |
| 读文件 | 搜 `files.read`，核对工作目录、调用方式和示例 |
| 在指定区域找色 | 搜「区域找色」，结合图示检查坐标、宽高和帧释放 |
| 给日志控件设过滤条件 | 搜 `setLogFilter` 或打开[控件与回调](API_EXTRAS.md) |
| 查 OpenCV 矩阵成员 | 搜 `opencv.Mat`，实例方法先取得对象再调用 |
| 确认引擎差异 | 阅读[接口参考](API_REFERENCE.md)、[详细实践](API_DETAILS.md)和[兼容说明](三引擎常用接口兼容说明.md) |

![区域找色示意](../../apps/app/src/main/assets/docs/images/guide-region.svg)

## 速查范围

条目按引擎、访问方式、模块和完整名称归类。全局、别名、构造器、属性、常量和 require 模块都在检索范围内。访问路径可能指向同一实现。Node.js 标准库按模块列出，Android 和第三方库不递归展开。动态注入的成员可能需要在具体脚本内检查。

- **枚举**表示在对应版本的手机运行时读到了这个名字。保留了[枚举清单](api-observed.json)中的版本号。
- **源码**表示在本地实现中找到了声明。参数名能从代码确定时会展示。重载、权限、输入范围、返回值和回调以对应引擎的说明及实际运行为准。
- **图解**用于说明布局或数据流。不同设备上的密度、颜色和控件外观可能有差异。

MCP 可以用 `search_api_docs` 传入 `engine` 和 `query`，再将结果中的 `id` 和 `indexSha256` 交给 `read_api_doc`。用 `probe_engine_api` 确认入口，用 `check_syntax` 检查语法。需要验证回调或权限时，再运行最小示例。

## 生成单文件离线版

在仓库根目录运行以下命令。生成和导出只依赖 Python 标准库。导出的 HTML 已嵌入脚本、样式、索引和配图，可单独复制到手机或电脑，用浏览器离线打开。

```sh
python -B tools/build-api-reference.py
python -B tools/build-api-reference.py --check
python -B tools/test-api-reference.py
python -B tools/test-api-surfaces.py
node tools/test-api-code.cjs
python -B tools/export-api-manual.py --output AI.js-Pro-API.html
```

更新接口时，先核对实现和脚本引擎，补充对应示例、中文释义或静态提取规则。更新设备快照时分别采集三引擎的全局名称、模块成员和 Node.js 内置模块，仅记录名称，不写入运行值、账号和设备路径。三引擎相同的 OpenCV 名称可以共用一份清单。重新生成后，App 和 MCP 会读取同一份索引。

手册的任务导航和模块速查参考了 [WuminPy 的离线文档](https://github.com/liu1352183717/wuminpy/blob/master/wuminpy/app/src/main/assets/docs/python_docs.html)。这里的示例和接口清单来自 AI.js Pro。
