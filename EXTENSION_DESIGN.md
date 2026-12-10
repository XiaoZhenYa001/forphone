# ForPhone 扩展系统总设计文档（框架架构 · 协议 · 交互规范）

> **单一总文档原则**：为避免文档分散、难以分辨各文件用途，ForPhone「扩展」模块的所有核心决策、架构设计、协议规范与交互细化均统一沉淀在本主文档中，按章节职责分层维护，后续新增专题直接在本文件内增量演进。  
> **前置红线**：所有扩展及宿主托管浮窗在体验与安全底线上遵守 [DEVELOPMENT.md](DEVELOPMENT.md) 的悬浮交互铁律与 [INTERACTION_SPEC.md](INTERACTION_SPEC.md) 的物理动效质感规范。

### 文档导读（各章节主要目的）

| 章节 | 核心目的 | 适合何时查阅 |
| --- | --- | --- |
| **第 0 章 · 活文档与独立思考原则** | 明确本文档是“参考蓝图而非教条”，鼓励未来 AI 与开发者以“让软件更美好”为最高标准独立判断与改进 | **任何开发者或 AI 接手前必读** |
| **第 1–2 章 · 决策与总架构** | 明确单主引擎路线、做什么/不做什么、五层系统架构与数据流 | 对齐方向、新成员上手、评审大架构 |
| **第 3–5 章 · 包协议与运行时** | 定义 `.fpext`/JSON 包结构、5 大模板、14 原子控件与双层逻辑沙箱 | 编写解析器、模板编译器、渲染器与 QuickJS 桥接 |
| **第 6–8 章 · 设置、安全与接力** | 定义双层设置、脱敏导出、权限与熔断状态机、**可演进护栏风险表**及跨工具接力 | 评审安全边界、排查配额瓶颈、设计工具联动 |
| **第 9 章 · 交互与信息架构（专题 B）** | 细化「扩展」Tab、「添加扩展」空间、**小巧玲珑微提示**、模板向导、导入审查、双层设置与侧栏悬浮交互流 | 评审产品交互闭环、设计前端页面与状态流转 |
| **第 10 章 · 源码演进与路线图** | 精确映射现有 Kotlin 文件解耦切入点与 Phase 0–3 交付里程碑 | 排期拆任务、启动编码重构 |
| **第 11 章 · 协议逐字段规格书（专题 A）** | 精确定义 `manifest / ui / settings` 逐字段 Schema、14 个原生原子控件、动作链原语、校验码表与完整样例 | 编写解析/校验/渲染引擎，或作为「AI 生成扩展」标准规范底本 |
| **第 12 章 · Phase 0 重构契约（专题 C）** | 定义可直接编码落地的 Kotlin 接口契约、旧偏好平滑迁移规则、三大内置工具适配与 5 步无回归实施清单 | 启动 Phase 0 宿主解耦编码与代码评审 |

---

## 0. 致未来的实现者（开发者与 AI）：让软件更美好的独立思考原则

> **唯一终极北极星：让 ForPhone 这款软件更美好——更小巧玲珑、更丝滑贴手、更安全可靠、更懂跨应用用户的真实需求。**

本文档是一份**凝聚前置思考的参考蓝图与起点，而不是必须机械照抄的教条或牢笼**。在后续真正动手实现、真机把玩与产品演进的过程中，**高度鼓励并期待未来的 AI 与开发者拥有自己的独立思考**：

1. **分清「产品底线」与「技术假设」，大胆质疑并超越后者**
   * **应当坚守的体验与安全底线**：不阻塞贴边把手与多工具并发、不牺牲 `LightService` 的轻量与系统保活、浮窗全屏 2D 自由拖动与坐标继承、克制小巧的微反馈（消灭生硬弹窗）、最小权限与敏感能力手势门控、单扩展故障绝不拖垮宿主、升级不丢用户数据。
   * **完全可以质疑、简化、重构甚至推翻的设计假设**：具体类名与包结构、14 个原子控件的增减、Schema 的字段细节、动作链与脚本的边界、护栏阈值（见第 7.3 节）、以及某条具体交互路径——只要你在实际落地中发现更优雅、更轻巧、手感更好或更易维护的解法。
2. **宁可有理有据地变好，也不要为了“严格遵守文档”而写僵化代码**
   * 如果在编码或真机体验中发现文档里某处显得过度设计、手感发涩、或与实际 Android ROM / 新技术存在更顺手的方案，**请主动提出你的分析与更优建议，以真实用户体验为准绳做决策**，不必被文档的字面条款束缚。
3. **进化留痕，一文共生**
   * 当你做出了比本文档更好的改进、或在实战中踩出了新边界时，请顺手将**「调整了什么 + 为什么这样让软件更美好」**回写更新到这份单一总文档中，让下一位接手的 AI 或开发者能站在更高的起点上持续迭代。

---

## 1. 已拍板的核心架构决策（ADR）

| 决策项 | 最终拍板方案 | 核心动因 |
| --- | --- | --- |
| **渲染主引擎** | **单主引擎（原生模板 + 声明式组件树 UI DSL）**，前期不做原生与 WebView 双引擎平级并存 | 避免 Compose + Native View + WebView 三栖割裂；避免 Chromium 拉高 `LightService` 常驻内存引发系统杀后台；确保 120Hz 弹簧动画与悬浮焦点兼容 |
| **扩展来源定位** | **官方模板自建 + 导入/导出分享包（`.fpext` / JSON）** | 零服务端依赖快速跑通闭环；纯文本 JSON 便于社群分享与 AI 直接生成 |
| **深度定制边界** | **自由拼装原生控件 + 样式/配色自定义 + 自定义业务逻辑** | 覆盖绝大部分实用跨应用工具场景；暂不背负像素级 `<Canvas>` 自由画板/游戏引擎复杂度 |
| **逻辑执行层** | **零代码 JSON 动作链（Action Pipeline）+ 内置 QuickJS 轻量 JS 沙箱** | 简单/模板扩展零虚拟机开销；复杂逻辑拥有完整 ES2020 表达力，全版本 Android 10–14 行为一致，包体增量仅 ~1–2MB |
| **内置工具关系** | **第一方扩展化（Dogfooding）** | 现有「屏幕常亮」「悬浮参考图」「分段浮块」统一迁入扩展注册内核，避免维护两套体系 |

### 1.1 框架范围边界（Scope Lock）

| 类别 | 明确纳入范围（一期/二期框架） | 明确暂不做（延后评估） |
| --- | --- | --- |
| **底座与注册** | 统一 `ExtensionRegistry`、内置工具一等公民化、侧栏排序与显隐托管 | 多 Gradle 模块拆分（保持单 `:app` 内清晰分包） |
| **分发与创建** | 5 类官方模板、一键展开深度定制（Eject）、`.fpext` ZIP 与单文件 JSON/剪贴板导入导出 | 在线扩展商店、账号云同步、审核后台 |
| **视图与定制** | 14 个精选原生原子控件、Compose + Overlay View 双端轻量渲染器、语义 Token 与自定义配色圆角、胶囊/首页自动派生 | 悬浮窗内嵌 WebView、手机端拖拽式可视化画布 IDE、像素级自由画板 |
| **设置与侧栏** | 声明式完整设置页 + 侧栏设置面快捷项 + 不可绕过的宿主托管底栏；4 种侧栏触发形态 + `OverlayHost` 托管壳 | 基于无障碍服务的前台 App 自动切换侧栏 |
| **安全与联动** | 独立隔离存储、能力权限清单、敏感能力手势门控、脚本超时/内存熔断；跨工具数据接力 I/O 端口 | 动态加载外部 DEX / 未隔离 APK 插件 |

---

## 2. 总体分层架构

### 2.1 五层系统架构图

```mermaid
flowchart TD
    subgraph L1["1. 扩展来源层 (Sources)"]
        S1["内置第一方扩展 (常亮 / 参考图 / 分段浮块)"]
        S2["官方模板向导 (5 类预置蓝图)"]
        S3["外部导入包 (.fpext ZIP / 单文件 JSON / 剪贴板)"]
    end

    subgraph L2["2. 注册与存储层 (Registry & Isolation)"]
        R1["ExtensionInstaller (校验 / 解包 / 升级 / 导出)"]
        R2["ExtensionRegistry (动态元数据 / 排序 / 启停 / 端口索引)"]
        R3["ExtensionPrefsStore (进侧栏 / 首页固定 / 排序 / 权限状态)"]
        R4["ExtensionDataStore (按 extensionId 隔离 KV / Secret 加密)"]
    end

    subgraph L3["3. 逻辑与安全沙箱层 (Runtime & Security)"]
        E1["ActionPipelineEngine (零代码 JSON 动作链)"]
        E2["QuickJsSandboxRuntime (按需冷启 JS 虚拟机)"]
        E3["CapabilityGuard (权限校验 / 手势门控 / 域名白名单)"]
        E4["FaultCircuitBreaker (超时 / 堆限 / 异常熔断与诊断日志)"]
    end

    subgraph L4["4. 声明式视图中间层 (Template & UI IR)"]
        U1["TemplateCompiler (模板参数 -> 标准 UiNode + Actions)"]
        U2["UiNode IR (14 个原子控件树 + 语义/自定义样式)"]
        U3["SurfaceDeriver (自动派生运行圆点 / 迷你胶囊 / 首页摘要)"]
    end

    subgraph L5["5. 原生双端宿主渲染层 (Host Presentation)"]
        P1["ComposeExtensionRenderer (主应用详情 / 设置 / 工坊预览)"]
        P2["OverlayViewRenderer (174dp 侧栏面板 / 浮窗 / 胶囊)"]
        P3["OverlayHostManager (2D 拖拽 / 坐标继承 / 焦点 / 抓屏隐身 / 通知)"]
        P4["LightSidebar Slot (统一工具列 + 设置面翻页)"]
    end

    S1 --> R2
    S2 --> U1
    S3 --> R1 --> R2
    R2 --> R3
    R2 --> R4
    R2 --> E1
    R2 --> E2
    E1 --> E3
    E2 --> E3
    E2 --> E4
    E1 --> U2
    E2 --> U2
    U1 --> U2
    U2 --> U3
    U2 --> P1
    U2 --> P2
    U3 --> P3
    U3 --> P4
    P2 --> P3
    P2 --> P4
```

### 2.2 单向数据流与交互闭环

扩展逻辑层**绝不直接持有任何 Android `View` 或 `WindowManager` 引用**。所有交互都走严格的单向事件与不可变快照：

```mermaid
sequenceDiagram
    participant User as "用户手势"
    participant Host as "OverlayHost / ComposeRenderer"
    participant Guard as "CapabilityGuard & Watchdog"
    participant RT as "ActionPipeline / QuickJS"
    participant Store as "隔离 DataStore"

    User->>Host: "点击按钮 / 滑动滑杆 / 输入文本 (带手势令牌)"
    Host->>Guard: "dispatch(UiEvent, gestureToken)"
    Guard->>RT: "在限时护栏内执行事件处理器"
    RT->>Store: "读写该扩展私有 state / 读取 settings"
    RT-->>Guard: "请求 HostEffect (如 copy / fetch / receipt / pipe)"
    Guard->>Guard: "校验能力授权 + 手势令牌 + 域名白名单"
    Guard-->>Host: "执行受控副作用 + 返回新 UiNode 快照与 CapsuleSummary"
    Host->>Host: "差量更新控件 / 触发 TactilePop 反馈 / 同步侧栏圆点"
```

---

## 3. 扩展包与清单协议（`.fpext` / JSON v1）

### 3.1 双载体无缝互通设计

为兼顾「聊天软件随手发」与「带多文件资源的复杂扩展」，协议原生支持两种载体并可无损互转：

1. **单文件 JSON（轻扩展载体）**
   * 所有配置、模板参数或声明式 UI、内联动作链（甚至短脚本）均收敛在单个 UTF-8 JSON 文本中。
   * 支持「从剪贴板导入」与「复制为文本分享」，也是最适合 AI（Prompt → JSON）直接生成的格式。
2. **`.fpext` 归档包（完整扩展载体，标准 ZIP 格式）**
   * 目录规范：
     ```text
     ext-package.fpext (ZIP)
     ├── manifest.json     # 必填：元信息、权限、触点入口、I/O 端口
     ├── settings.json     # 可选：完整设置页 Schema 与侧栏快捷项声明
     ├── ui.json           # 可选：模板参数或深度自定义 UiNode 树
     ├── logic.js          # 可选：QuickJS 业务逻辑脚本（ES2020）
     └── assets/           # 可选：图标与本地轻量图（仅白名单 .svg / .png / .webp）
     ```
   * **解压安全红线**：校验 ZIP 条目严防 `../` 路径穿越（Zip Slip）、禁止软链接、校验解压后总大小防压缩炸弹（Zip Bomb）。

### 3.2 `manifest.json` 核心契约规范

```json
{
  "schemaVersion": 1,
  "apiVersion": 1,
  "id": "user.fx_converter",
  "meta": {
    "name": "实时汇率速算",
    "summary": "输入金额即时换算常用币种，一键复制结果",
    "version": "1.0.0",
    "author": "ForPhone User",
    "icon": "preset:calculator",
    "accentTint": "#ECE7F9"
  },
  "surfaces": {
    "sidebar": {
      "supported": true,
      "defaultShown": true,
      "invokeMode": "inline_panel",
      "allowPinDetach": true
    },
    "floating": {
      "supported": true,
      "defaultWidthDp": 188,
      "allowCapsule": true,
      "needsIme": true
    },
    "homeCard": {
      "supported": true,
      "defaultPinnedToHome": false
    }
  },
  "capabilities": [
    { "id": "clipboard.write" },
    { "id": "storage.local" },
    { "id": "network.fetch", "domains": ["open.er-api.com"] }
  ],
  "ioPorts": {
    "inputs": ["text"],
    "outputs": ["text", "snippet"]
  },
  "template": {
    "id": "tpl.calculator_form",
    "ejected": false
  },
  "entry": {
    "settings": "settings.json",
    "ui": "ui.json",
    "logic": "logic.js"
  }
}
```

#### 关键字段语义约束
* **`id` 命名空间隔离**：
  * `builtin.*` 保留给系统第一方扩展（如 `builtin.keep_awake`、`builtin.reference_image`、`builtin.snippet_blocks`），外部包禁止冒用。
  * `user.<slug>` 或反向域名 `com.<author>.<name>` 用于用户自建与导入扩展；导入同 `id` 包时触发**升级/覆盖确认流**（保留已保存的 `settings` 与 `state`）。
* **`surfaces.sidebar.invokeMode`**（4 种标准侧栏触发形态）：
  * `direct_action`：点图标立即执行主动作并收起侧栏，通过原地微反馈胶囊回报结果。
  * `inline_panel`：在 174dp 侧栏面板内展开交互区，点顶部图钉可脱离为独立悬浮窗。
  * `detached_overlay`：直接呼出或聚焦独立悬浮窗/迷你胶囊（侧栏自动收起，边缘把手保持可用）。
  * `open_page`：跳转主应用内扩展工作页（适合重输入/长列表工具）。

---

## 4. 「模板 → 深度定制」一体化视图体系

### 4.1 模板即蓝图 + 一键 Eject 机制

为了避免维护“模板一套渲染器、自定义另一套渲染器”，框架采用统一编译思路：
1. **模板态（`template.ejected = false`）**：用户只填写高阶参数（如公式、预设按钮、提示词、字段项），宿主内置的 `TemplateCompiler` 在加载时将其动态编译为标准的 `UiNode` 树 + `ActionPipeline` + `settingsSchema`。
2. **深度定制态（`template.ejected = true`）**：用户点击「转为自定义」后，框架将当前模板的编译产物**固化写回**为该扩展私有的 `ui.json` + `settings.json` + 可选 `logic.js`；原 `extensionId`、侧栏位置、已存用户数据全部保留，用户可继续自由调整控件结构、配色样式与 JS 逻辑。

### 4.2 首批 5 类官方标准模板

| 模板 ID | 定位与典型场景 | 默认触发形态 | 胶囊 / 输入法 | 典型配置项 |
| --- | --- | --- | --- | --- |
| `tpl.quick_action` | **快捷动作**：剪贴板文本清洗、URL 跳转、Webhook 触发、快捷发送 | `direct_action` | 无需浮窗 / 无 IME | 动作链步骤、输入源、回执文案 |
| `tpl.floating_card` | **悬浮信息/速记卡**：话术模板、常用地址/税号、快捷清单、只读参考卡 | `detached_overlay` | 支持胶囊 / 可选 IME | 条目列表、一键复制行为、卡片配色 |
| `tpl.calculator_form` | **表单与速算**：汇率/单位换算、咖啡粉水比、折扣/房贷计算器 | `inline_panel`（可置顶） | 支持胶囊 / 按需 IME | 输入项、滑杆/预设、公式或 JS 算子、输出格式 |
| `tpl.tracker_timer` | **计时与计数**：番茄钟、冲煮分段计时、喝水/组数计数器、进度打卡 | `inline_panel`（可置顶） | 强胶囊（实时读数）/ 无 IME | 目标步长、预设时长、提醒触觉与回执 |
| `tpl.screen_assist` | **屏幕辅助贴层**：阅读高亮行尺、构图网格、防误触半透锁屏罩 | `detached_overlay` | 支持胶囊 / 无 IME | 透明度、线条/网格样式、触摸穿透开关 |

### 4.3 精选原生原子控件库（UI IR v1 · 14 个核心控件）

所有控件由 `ComposeExtensionRenderer` 与 `OverlayViewRenderer` 双端原生实现，确保主界面和悬浮窗手感完全一致：

| 分类 | 控件类型（`type`） | 关键属性与原生质感保障 |
| --- | --- | --- |
| **布局容器 (5)** | `column` / `row` / `stack` / `card` / `scroll` | 支持 `gap`、`padding`、`align`、`weight`、`bg`、`border`、`radius`、`visibleIf`；辅助节点支持 `spacer`、`divider` |
| **展示控件 (4)** | `text`、`badge`、`icon`、`progress` | `text` 支持 `tabular: true`（强制 `tnum` 等宽数字）；`progress` 强制 `scaleX` 渲染杜绝每帧 relayout |
| **交互控件 (5)** | `button`、`chipGroup`、`toggle`、`slider`、`textInput`（+ `wheelPicker` 复用） | `button` 统一接入 `TactileBinder` 零分配按压；`chipGroup` 原生带共享滑动底块；`textInput` 在悬浮态自动触发 `FLAG_NOT_FOCUSABLE` 按需获焦与失焦释放 |

### 4.4 样式定制与质感护栏

允许扩展在任何控件节点上声明 `style` 对象进行深度视觉定制，同时通过规则守住 ForPhone 整体美感：
* **语义 Token 与自由配色并存**：颜色字段既可写语义变量（`@paper`、`@lilac`、`@accent`、`@ink`、`@secondary`、`@emerald`、`@danger`）自动贴合主题，也可写任意 `#RRGGBB` / `#AARRGGBB` 十六进制色值自定义风格。
* **宿主锁定外壳几何**：浮窗外框阴影、2D 拖动拾起态抬升（`scale 1.025 + elevation 10dp`）、安全区收敛、同心圆角上限均由 `OverlayHost` 统一兜底，防止劣质配置把浮窗画变形或拖出屏幕外。
* **多形态自动派生**：扩展只需在状态快照中输出轻量 `summary` 对象：
  ```json
  {
    "isRunning": true,
    "badgeText": "¥724",
    "capsuleTitle": "USD→CNY",
    "capsuleValue": "724.50",
    "capsuleAction": { "label": "复制", "event": "copy_result" }
  }
  ```
  即便作者没有单独编写迷你胶囊或首页卡片的 `ui`，宿主也能自动合成符合 `150×38dp` 规范的收窄胶囊、侧栏运行圆点、首页快捷行与前台通知栏摘要。

---

## 5. 双层逻辑运行时与 Host Bridge API

### 5.1 L1：零代码动作链引擎（`ActionPipelineEngine`）

面向所有官方模板与轻量 JSON 扩展，纯 Kotlin 同步/协程解释执行，**不启动任何 JS 引擎**：
* **支持语法**：顺序步骤数组 + 简单条件分支（`if`）+ 模板插值表达式（`{{state.amount}}`、`{{settings.rate}}`、`{{event.value}}`）。
* **内置动作原语**：
  * **状态操作**：`state.set`、`state.toggle`、`state.increment`、`state.reset`
  * **数据处理**：`math.eval`（安全算术求值器，非 eval）、`text.format`、`text.regexReplace`、`text.splitJoin`
  * **宿主交互**：`clipboard.copy`、`clipboard.read`（需手势）、`ui.receipt`（原地微反馈胶囊，禁用系统 Toast）、`ui.haptic`、`host.toggleCapsule`、`host.collapseSidebar`、`host.closeOverlay`
  * **外部与联动**：`http.fetch`（白名单域名 JSON 提取）、`intent.openUrl`、`pipe.emit`（向分段浮块/其他扩展输出）

### 5.2 L2：QuickJS 轻量逻辑沙箱（`QuickJsSandboxRuntime`）

当扩展声明 `logic.js` 时按需拉起独立沙箱实例，关闭/挂起后可自动释放上下文。

#### 扩展脚本生命周期钩子
```javascript
// logic.js 标准导出结构
export default {
  onInit(ctx) {
    // 返回初始状态（会自动合并已持久化的 state）
    return { amount: "100", rate: 7.24, result: "724.00" };
  },

  async onEvent(event, ctx) {
    // event = { id: "copy_btn", type: "click" | "change", value: ... }
    if (event.id === "amount_input") {
      const num = parseFloat(event.value) || 0;
      const res = (num * ctx.settings.get("customRate", 7.24)).toFixed(2);
      ctx.state.patch({ amount: event.value, result: res });
    }
    if (event.id === "copy_result") {
      ctx.host.copy(ctx.state.get("result"));
      ctx.host.receipt("✓ 已复制 " + ctx.state.get("result"), "success");
    }
  },

  onSettingsChanged(changedKeys, ctx) {
    // 用户在侧栏设置面或完整设置页修改配置后实时回调
  },

  onPipeInput(payload, ctx) {
    // 接收来自参考图 / 分段浮块 / 系统分享的跨工具数据
  },

  // 可选：动态计算 UI 绑定或返回定制 UiNode 树与胶囊摘要
  render(state, settings) {
    return {
      summary: {
        isRunning: true,
        capsuleTitle: "汇率",
        capsuleValue: "¥" + state.result
      }
    };
  }
};
```

#### 注入的 `ctx` 宿主桥接 API（最小暴露面）
* `ctx.state`：`get(key, fallback)` / `patch(obj)` / `persist()`（写入该扩展隔离持久化区）
* `ctx.settings`：`get(key, fallback)`（只读；敏感 `secret` 字段仅可由宿主注入请求头模板，避免脚本误打日志泄露）
* `ctx.host`：`copy(text)` / `readClipboard()` / `receipt(msg, tone)` / `haptic(kind)` / `toCapsule()` / `toExpanded()` / `dismiss()`
* `ctx.net`：`fetch(url, options)`（强制经宿主网络代理执行，先验域名白名单，单次超时上限 8s，响应体上限 512KB）
* `ctx.pipe`：`emit(type, data)`（投递给分段浮块、剪贴板或目标扩展）
* `ctx.timer`：`setTimeout` / `setInterval`（受宿主生命周期管理，挂起即暂停，销毁全清理，最小间隔受护栏约束）

---

## 6. 双层设置协议与安全脱敏机制

扩展的设置项由一份统一的 `settings.json` 驱动，同时服务于**侧边栏「设置面」**与**主应用「完整设置页」**：

```json
{
  "sections": [
    {
      "title": "换算参数",
      "items": [
        {
          "key": "customRate",
          "type": "number",
          "label": "默认汇率",
          "default": 7.24,
          "quickInSidebar": true
        },
        {
          "key": "precision",
          "type": "segmented",
          "label": "小数位数",
          "options": [
            { "value": 0, "label": "整数" },
            { "value": 2, "label": "2 位" },
            { "value": 4, "label": "4 位" }
          ],
          "default": 2,
          "quickInSidebar": true
        },
        {
          "key": "apiKey",
          "type": "secret",
          "label": "接口密钥（可选）",
          "placeholder": "仅本机加密保存，导出时自动剔除"
        }
      ]
    }
  ]
}
```

* **支持的设置项类型**：`toggle`、`slider`、`segmented`、`select`、`text`、`number`、`secret`、`action`、`section`。
* **侧栏快捷设置映射**：凡标注 `quickInSidebar: true` 的项（宿主最多取前 3 项，保证窄面板不冗长），直接映射到侧栏「设置面」的微调面板。
* **宿主强制托管底栏**：扩展无权屏蔽或篡改，固定由宿主渲染「在侧边栏中显示」「固定到首页工作台」「能力权限逐项开关」「诊断日志」「清空数据」「导出分享」「停用/卸载」。

> [!IMPORTANT]
> **敏感配置脱敏保护**：`type = "secret"` 字段独立存入 Android Keystore / 加密偏好区；用户执行「导出分享包（`.fpext` / JSON）」时，宿主**强制自动剥离**所有 `secret` 值与个人运行态 `state`，只导出纯净扩展定义与非敏感默认值，杜绝分享包时意外泄露个人密钥。

---

## 7. 安全权限、生命周期与可演进护栏

### 7.1 扩展生命周期状态机

```mermaid
stateDiagram-v2
    [*] --> Installed: "模板创建 / 导入包校验通过"
    Installed --> Enabled: "启用扩展 (默认自动启用)"
    Enabled --> Installed: "用户手动停用"

    Enabled --> Active: "用户点击侧栏 / 首页 / 接力触发"
    Active --> Enabled: "用户关闭浮窗 / 收起面板 (回收 QuickJS)"

    Active --> Suspended: "锁屏 / 抓屏临时隐身 / 悬浮权被撤"
    Suspended --> Active: "抓屏结束恢复显示"
    Suspended --> Enabled: "锁屏结束或权限丢失清理会话"

    Active --> Faulted: "脚本异常 / 超时 / OOM / 渲染超限"
    Enabled --> Faulted: "包损坏或版本不兼容"
    Faulted --> Enabled: "用户点击重置恢复或升级修复"

    Installed --> [*]: "卸载 (彻底清除包与隔离数据)"
    Enabled --> [*]: "卸载"
    Faulted --> [*]: "卸载"
```

### 7.2 能力权限矩阵（Capability-Based Security）

| Capability ID | 风险级别 | 门控策略 | 说明与降级 |
| --- | --- | --- | --- |
| `storage.local` | 低 | 安装时明示 | 仅可读写本扩展独立命名空间，单扩展配额受护栏约束 |
| `clipboard.write` | 低 | 安装时明示 | 允许写入剪贴板（配合原地复制微反馈） |
| `clipboard.read` | **中** | **强制手势门控** | 仅允许在用户主动点击事件后的 `1500ms` 窗口内单次读取，严禁定时器后台偷读 |
| `screen.capture` | **高** | **强制手势门控 + 系统授权** | 复用 `LightService` 单帧抓屏流程（自动隐身所有浮窗、不存相册），仅返回当次裁剪/帧句柄 |
| `network.fetch` | **中** | **域名白名单 + 仅 HTTPS** | 清单列明精确域名；可在扩展设置页一键断网，断网后自动走缓存或降级提示 |
| `intent.launch` | 中 | **强制手势门控** | 仅允许响应用户点击打开 `https://` 或显式白名单 Scheme，防后台静默拉起其他 App |
| `device.send` | 中 | 预留能力 | 衔接未来「设备」Tab 的跨设备发送通道 |

### 7.3 资源配额与权限红线：当前基线 vs 未来触顶风险与演化预案

> [!NOTE]
> **为什么单列“未来触顶风险”？**  
> 以下阈值均为**一期 MVP 的保守基线**（当前符合轻量化与安全目标），但随着扩展生态丰富与设备形态（如折叠屏/平板/离线词库/局域网工具）演进，部分约束未来大概率会遇到合理突破需求。提前将**触发信号**与**演化预案**记入文档，并在运行时埋点记录本地诊断日志，便于第一时间发现瓶颈而非被硬编码卡死。

| 护栏维度 | 当前初始基线（MVP） | 未来可能不适用的典型场景 | 发现问题的观测信号（本地诊断） | 提前预留的演化预案 |
| --- | --- | --- | --- | --- |
| **单包大小上限** | `.fpext` ≤ `2MB`（单文件 ≤ `512KB`） | 带离线词典、多张高清示例图、自定义图标集的实用扩展 | 导入时因体积超限被拒的频次与实际包体分布 | 区分「代码与清单区 ≤ 2MB」与「只读数据/资源分片区（按需流式读取，可扩展至 10MB+）」 |
| **单次 JS 执行超时** | 同步事件 ≤ `200ms` | 长文本复杂正则批量清洗、大列表排序、老旧低端机首次冷启 | Watchdog 超时熔断率、按 `onInit` vs `onEvent` 耗时分布 | 拆分双通道：**UI 交互回调保持 ≤ 100ms** 保证不掉帧，**耗时计算转入异步 Worker 通道（≤ 1500ms，带加载态）** |
| **单实例 JS 堆内存** | ≤ `8MB` | 缓存上千条离线数据、大型 JSON 响应解析、多页签复杂状态 | 沙箱峰值堆占比 & OOM 熔断记录 | 按设备总 RAM 动态分级（如 8GB/12GB+ 放宽至 16–24MB）；引导大数据集走宿主 `DataStore` 分页查询，不常驻 JS 堆 |
| **同时活跃独立浮窗数** | 最多 `4` 个（超出自动收窄最早浮窗为胶囊） | 折叠屏展开态 / 平板多任务场景下，用户想同时并排贴 5–6 个浮窗 | 触发自动收窄的频次与用户立即重新展开的回撤率 | 按屏幕可用短边宽度（`smallestScreenWidthDp`）动态推导上限（手机 4 / 折叠屏与平板 6–8），并在高级设置开放自定义 |
| **联网安全策略** | 强制精确域名白名单 + 仅 HTTPS（禁止 `*` 与裸 IP） | 极客用户连接自家局域网 NAS、电脑本地调试服务（`http://192.168.x.x`）或动态多子域 Webhook | 网络层因非 HTTPS 或域名不匹配被拦截的报错日志 | 后续增加「高级/开发者高敏确认项」：显式单独授权某扩展访问局域网私网段或用户手动追加信任域名（带醒目风险标） |
| **单次渲染 UI 节点数** | 节点总数 ≤ `120`、嵌套深度 ≤ `8` | 长清单、历史记录列表、多行对照表类扩展极易突破 120 个节点 | 渲染层触发节点数裁剪告警的扩展类型 | 为 `scroll` 升级虚拟列表控件 `virtualList`（Compose `LazyColumn` / View `RecyclerView`），改为仅限制**单屏可见虚拟节点数**而非数据总条数 |
| **JS 定时器最小间隔** | `setInterval` ≥ `250ms` | 毫秒秒表、高精度节拍器、高频平滑倒计时读数 | 扩展请求更短间隔被宿主强制钳位（clamp）的告警次数 | **严禁放开 JS 16ms 轮询**；改为由宿主提供原生 `countdown / stopwatch` 控件，JS 只下发时间戳 `anchorEpochMs`，由宿主原生 UI 线程 60/120fps 本地驱动 |
| **单扩展本地存储配额** | `storage.local` ≤ `1MB` | 笔记/摘录聚合、长时间打卡历史记录 | 存储写入触发 `QUOTA_EXCEEDED` 次数 | 支持在扩展设置页查看占用大小，并提供可按需扩充配额或定期归档导出清理 |

* **实现要求**：上述所有阈值**必须收口到单一配置对象 `ExtensionGuardrails`**（严禁散落魔数），并在 `FaultCircuitBreaker` 与 `ExtensionDiagnostics` 中记录“接近阈值（≥ 80%）”与“触发拦截”的轻量本地事件，方便实测调优。

---

## 8. 跨工具数据接力协议（Inter-Extension Pipe v1）

为让「扩展」与现有工具及未来「设备」模块形成 1+1 > 2 的联动，框架内置轻量数据载体协议 `PipePayload`：

| 载体类型 | 数据内容 | 典型上游来源 | 典型下游去向 |
| --- | --- | --- | --- |
| `text` | 纯文本字符串（≤ 64KB） | 分段浮块、系统分享、剪贴板触发 | 翻译/格式化/汇率扩展、设备发送 |
| `image` | 临时进程内 `Bitmap` 引用 / 私有缓存 URI | 悬浮参考图（抓屏/选图）、系统分享 | OCR / 取色 / 识图类扩展 |
| `snippet` | 结构化分段数组 `List<String>` | 任意扩展产出（如模板生成、提炼结果） | 直接新建或追加至「分段浮块」 |
| `url` | 规范化 URL + 可选标题 | 剪贴板 / 系统分享 | 链接清理、二维码生成、设备发送 |

**解耦机制**：上游工具不写死任何具体扩展 ID，只向 `ExtensionRegistry.queryByInputPort(type)` 查询匹配的已启用扩展并展示轻入口。

---

## 9. 扩展交互与信息架构详细设计（专题 B）

> **本章边界**：聚焦**信息架构、页面职责、完整用户旅程状态流、双层设置交互与侧栏/浮窗手感协同**；具体像素间距、配色细节与组件排布留待前端视觉稿阶段确定。

### 9.1 全局信息架构与三底栏分工

```mermaid
flowchart LR
    subgraph Tabs["主应用三底栏 (PrimaryTabs)"]
        T1["工具 (工作台)"]
        T2["设备 (跨设备)"]
        T3["扩展 (装配间与工坊)"]
    end

    subgraph ExtHub["扩展 Tab 内部结构"]
        E_Add["添加扩展空间 (新建模板 / 导入文件 / 剪贴板导入)"]
        E_List["已安装扩展区 (运行中 / 已进侧栏 / 仅应用内 / 已停用或熔断)"]
    end

    subgraph SubPages["扩展子页面路由 (Push / Pop)"]
        P_Wiz["模板新建向导 + 实时沙盒试跑"]
        P_Imp["导入校验与权限审查卡"]
        P_Det["扩展详情与完整设置页 (+ 宿主托管底栏)"]
        P_Cus["深度自定义编辑页 (Eject 后解锁)"]
        P_Log["故障熔断与诊断日志页"]
    end

    T3 --> E_Add
    T3 --> E_List
    E_Add --> P_Wiz
    E_Add --> P_Imp
    E_List --> P_Det
    P_Wiz --> P_Det
    P_Imp --> P_Det
    P_Det --> P_Cus
    P_Det --> P_Log
    P_Det -.->|"固定到首页开关"| T1
    P_Det -.->|"在侧边栏中显示开关"| Sidebar["侧边栏工具列 + 设置面"]
```

#### 「工具」Tab 与「扩展」Tab 的清晰防污染边界
* **「工具」Tab（高频工作台）**：只放侧栏预览卡、三大核心内置工具、以及用户显式打开**「固定到首页」**的高频扩展。即使装了 15 个扩展，首页依然短小精悍、打开就能直达核心操作。
* **「扩展」Tab（装配间与工坊）**：统一承担“添新、管理、配置、排错”四大职责：
  1. **「添加扩展」空间**始终位于顶部第一视觉区，让“新增自己的扩展”成为核心行动点；
  2. **「已安装扩展」区**清晰反馈运行态（如运行中圆点、已进侧栏标、熔断告警标），支持快速开关与进入详情设置。

#### 「小巧玲珑」微提示准则（Micro-Craft Hint）
ForPhone 扩展的核心气质是**「小巧玲珑、随手即用、用完不占地」**，不是重型应用集合。在交互上通过 **3 处克制的微型提示** 传递并守住这一气质：
1. **定位微提示（装配引导）**：在「扩展」Tab 顶部或「添加扩展」入口处附带一句极简轻提示（如 *“小巧玲珑的跨应用微工具：随手呼出，用完收起”*），让用户与创作者一眼建立“做轻、做专”的心理预期。
2. **轻巧度建议提示（创建与导入审查）**：在模板新建、导入 `.fpext`/JSON 或深度编辑时，静态检查除硬红线拦截外，额外提供温和的**「轻巧度微标 / 建议提示」**（如体积极轻、贴合侧栏窄屏；当单个面板控件过多或内容偏高时，温和提示“精简为小巧卡片在侧栏里会更顺手”，不阻断安装）。
3. **运行期微型胶囊提示（零打扰反馈）**：扩展触发快捷动作、保存设置、导出脱敏、或并发触顶自动将旧浮窗收窄为胶囊时，一律以**小巧玲珑的原地微型胶囊（Micro-Pill）**短促呈现并自动收拢，不弹窗、不遮挡底层 App 主视野。

---

### 9.2 「添加扩展」空间的 3 条核心交互闭环

#### 闭环 1：从官方模板新建（低门槛 + 所见即所得试跑）
1. **选模板**：展示 5 类官方模板，每项清晰标出**“能做什么 + 侧栏展开形态（即点即发 / 侧栏面板 / 独立浮窗）”**。点选后自动预填一组开箱可用的示范参数，拒绝冷冰冰的空白表单。
2. **轻配置 + 原地实时试跑（核心体验）**：
   * 用户调整名称、图标、配色、核心参数或动作步骤；
   * 任何时候可点**「试跑预览」**，无需先保存退出——原地弹出 1:1 真实渲染的交互预览卡片（支持切换查看“展开面板态”和“收窄胶囊态”），可直接输字、点按钮、验证计算和复制回执。
3. **完成装配**：
   * 点击「添加扩展」时提供轻量化前置选项：**「同时加入侧边栏」**（默认按模板推荐值勾选）；
   * 落盘后通过 `TactilePop` 原地完成回执收口（禁用系统 Toast），返回扩展列表并高亮刚创建的扩展，附带一键「立即呼出体验」操作。

#### 闭环 2：导入分享包（`.fpext` 文件 / 剪贴板 JSON / 外部打开）
1. **零骚扰入口**：
   * 支持「选择文件（`.fpext` / `.json`）」、「从剪贴板导入」以及在其他 App 点击 `.fpext` 文件选择「用 ForPhone 打开」三种拉起方式；
   * **隐私铁律**：**绝不在打开「扩展」页时自动偷读剪贴板**，仅在用户主动点击「从剪贴板导入」瞬间读取一次。
2. **静态预检与可读报错**：
   * 校验 JSON 语法、ZIP 路径安全、`schemaVersion / apiVersion` 兼容性、字段完整性；
   * 若失败（例如用户让 AI 生成的 JSON 漏了个逗号或写错控件名），**原地给出精准定位提示**（如 `ui.json -> children[2].type: 未知控件 "datepicker"`），方便一键复制错误原因回去修正，杜绝泛泛而谈的“解析失败”。
3. **导入审查卡（Install Review Gate）**：
   * 校验通过后必经审查页，分三段确认：
     * **身份与版本关系**：名称、图标、版本、作者；若本机已有同 `id` 扩展，醒目标注「升级（v1.0 → v1.1）」或「覆盖重装」，并明确告知**“保留你当前的设置项与运行数据”**。
     * **权限与风险分级表**：低风险能力（本地存储、写入剪贴板）一行摘要；中/高风险能力（读取剪贴板、单帧抓屏、联网域名）高亮展示精确域名与“仅点击时触发”说明，**允许用户在点安装前就先关闭某项非必需权限（如先禁联网）**。
     * **确认落盘**：勾选是否立即加入侧边栏 → 确认安装。

#### 闭环 3：模板「一键转为深度自定义（Eject）」与导出分享
* **Eject 保护流**：
  * 位于模板类扩展的详情/设置页内，触发时弹出清晰说明卡：**“展开后可自由增删控件、修改配色与编写逻辑；保留全部已有配置与数据，但无法退回简化模板表单”**；
  * 系统在执行展开前自动打一份原模板快照，防止改坏后无路可退；展开后立即解锁定制编辑与导出 `.fpext` 能力。
* **导出分享流**：
  * 点击「导出分享」提供两种输出：**导出 `.fpext` 文件**（走系统分享面板）或**复制轻扩展 JSON 文本**（适合无外部图片资源的纯配置/轻脚本扩展）；
  * 若检测到扩展含 `secret` 设置项，导出完成原地微反馈明确告知「已导出（敏感密钥已自动脱敏剔除）」。

---

### 9.3 双层「设置」交互流

#### 第一层：侧边栏「设置面」原地微调（零跳出跨应用操作）
沿用 [LightSidebar.kt](app/src/main/java/com/example/forphone/LightSidebar.kt#L695-L848) 既有的「工具 ↔ 设置」横滑/底栏翻面肌肉记忆：
* **有 `quickInSidebar` 项（1–3 项）的扩展**：
  * 在设置面点击该扩展带齿轮角标的图标 → 容器通过单画布真容器形变（`54dp → 174dp`）平滑展开为**快捷设置面板**；
  * 顶部统一由宿主提供 `< 扩展名（设置）` 返回按钮 + `图钉`（可选原地置顶）；
  * 内部控件修改**即时生效并实时同步至屏幕上正在运行的该扩展浮窗**，触发 `Haptics.tick` 与轻微微光反馈，无需再点“确定/保存”。
* **未声明 `quickInSidebar` 的扩展**：
  * 在设置面点击该图标不会死点无反应——侧栏平滑收起并直接打开主应用中该扩展的完整设置页，保证每颗图标都有确定预期。

#### 第二层：主应用内「扩展详情与完整设置页」
页面自上而下分为 **3 个稳定逻辑区**（与现有 `TimerDetail` / `ReferenceDetail` / `SnippetDetail` 体验完全统一）：
1. **顶部操盘与预览区**：展示当前状态胶囊（`运行中` / `已休眠` / `已熔断`）、主操作按钮（呼出浮窗 / 聚焦浮窗 / 停止运行）、以及扩展可选的自定义工作/预览区。
2. **扩展自有设置区**：按 `settings.json` 自动渲染分组配置；`secret` 密钥默认星号掩码、点按临时明文查看，旁注加密脱敏提示；如扩展含「重置默认参数」动作项，点击触发原地微反馈确认。
3. **宿主强制托管底栏（统一不可绕过）**：
   * **「在侧边栏中显示」开关**：复用 `ToolSidebarToggleCard` 交互，与「侧边栏布局页」及 `MiniPhone` 预览实时双向同步；
   * **「固定到首页工作台」开关**：控制是否出现在 `工具` Tab 快捷列表；
   * **「权限与安全」项**：展开可逐项撤回或重授某能力（如临时断网），并展示最近一次权限使用记录；
   * **「管理与维护」操作组**：查看运行/熔断日志（红点提示异常）、导出分享、转为自定义（模板态可见）、清空扩展数据、停用、卸载。

---

### 9.4 并入侧边栏与悬浮层的高频交互编排

#### 1. 侧边栏多扩展秩序管理
* **动态排序与启停**：在现有「侧边栏布局页」（[MainActivity.kt](app/src/main/java/com/example/forphone/MainActivity.kt#L467-L504)）的「侧边栏显示的工具」列表中，统一列出内置工具与已启用扩展，支持独立开关与**长按拖拽排序**（拖动中微抬起 + `Haptics.tick` 过格反馈，实时映射至 `MiniPhone` 预览）。
* **侧栏容量溢出处理**：
  * 侧栏工具列高度沿用 `min(250dp, 40% 屏高)`，超过 4–5 个启用工具时支持顺滑纵向滚动，边缘出现极轻的渐变遮罩提示“下方还有工具”；
  * `MiniPhone` 预览内动态展示前 3 个已启用图标，超出时底部显示紧凑 `+N` 微标，不撑破手机示意图。

#### 2. 侧边栏点击后的 4 种触发动效编排（严格遵守 `INTERACTION_SPEC.md`）

| `invokeMode` | 点击后的视觉与触觉闭环 | `EdgeHandle` 状态 |
| --- | --- | --- |
| **`direct_action`** | 图标按压回弹 + `Haptics.confirm` → 侧栏以 `FluidMorph` 收起 → 贴近原停靠边缘弹出原地微反馈回执胶囊（如 `✓ 已清洗并复制`），`1.4s` 后轻盈收拢 | 立即恢复边缘待命 |
| **`inline_panel`** | 单画布 `Outline` 真容器形变（`54dp → 174dp`，零文字拉伸）；顶栏由宿主统一绘制「`< 名称` + `图钉` + `收窄/主动作`」；点图钉即以当前屏幕坐标无跳变脱离为独立浮窗 | 未脱离时隐藏；脱离瞬间立即回边缘待命 |
| **`detached_overlay`** | 侧栏平滑收起，同时目标独立浮窗在记忆坐标（或安全默认坐标）以 `FluidMorph` 轻盈显现；若该浮窗已存在则脉冲高亮聚焦，若处于胶囊态则原地展开 | 立即恢复边缘待命 |
| **`open_page`** | 侧栏收起，直接拉起主应用并路由至该扩展工作/详情页 | 保持可用 |

#### 3. 统一宿主悬浮外壳交互契约（`ManagedFloatingShell`）
无论用户装了哪类扩展，只要变成独立浮窗，操作肌肉记忆完全一致：
* **2D 全屏自由拖动**：拖动顶部栏或空白拖拽区，起手同步抬起（`scale 1.025` + `elevation 10dp` + `Haptics.tick`），松手极短程惯性滑行（≤ `28dp`）并经 `GentleSettle` 收敛在屏幕安全区内。
* **展开态 ↔ 迷你胶囊态**：点击「收窄胶囊」或双击标题栏，**继承当前悬浮坐标**（严禁跳回边缘），容器轮廓以 `FluidMorph` 真形变为 `150×38dp` 紧凑胶囊，胶囊内展示「图标 + 实时摘要 + 1 个高频操作芯片（可选）+ 展开/关闭」。
* **软键盘按需焦点**：默认全程 `FLAG_NOT_FOCUSABLE` 不干扰底层 App 返回键；仅当用户点中扩展内的 `textInput` 时，宿主临时切为可获焦并唤起输入法；点击浮窗外部或按系统返回键立即收起输入法并恢复 `FLAG_NOT_FOCUSABLE`。
* **跨工具数据接力（Pipe UX）**：当悬浮参考图或分段浮块探测到至少 1 个匹配 `ioPorts.inputs` 的已启用扩展时，在其操作栏呈现轻量化「递给扩展（↗）」入口——仅 1 个匹配时支持快捷直达，多个匹配时原地展开紧凑选择胶囊，选定后直接把载荷送入目标扩展 `onPipeInput` 并呈现结果。

---

### 9.5 异常态、空态与边界体验自检标准

| 场景 | 交互处理标准 |
| --- | --- |
| **首次进入「扩展」Tab（零用户扩展）** | 不展示死板的空白页；顶部突出「添加扩展」空间，下方提供 2–3 张可一键点开试玩的「官方示范模板卡片」，让用户 10 秒理解扩展能做什么 |
| **侧栏全部工具都被关闭** | 延续现有 [LightSidebar.kt](app/src/main/java/com/example/forphone/LightSidebar.kt#L671-L690) 行为：拉出侧栏显示单枚设置图标，点按直达「侧边栏布局页」重新勾选 |
| **独立浮窗触及并发上限（默认 4 个）** | 绝不粗暴报错拒开或直接销毁旧浮窗；**自动将最久未交互的独立浮窗平滑收窄为迷你胶囊**保留数据，同时弹出极轻原地提示 |
| **运行中脚本异常或超时熔断** | 浮窗不闪退、不拖垮侧栏；原地切换为柔和警示卡「运行异常（超时/报错）」，提供「查看日志」「重置重试」「关闭」三选一；扩展列表同步挂出告警角标 |
| **系统撤销悬浮窗权限** | `LightService` 监听到权限变化后，优雅触发所有活跃扩展的 `onSuspend` 持久化当前状态并安全移除窗口，不丢数据 |
| **卸载正在运行的扩展** | 需二次确认（若含私有数据则明示“将一并清除该扩展保存的数据”）；确认后按顺序：淡出关闭浮窗 → 释放 QuickJS → 移除侧栏图标与通知 → 彻底清除沙箱文件，零僵尸窗口 |
| **导入高版本 `apiVersion` 扩展包** | 明确告知“此扩展需要更高版本的 ForPhone（要求 API vX，当前 v1）”，不强行解析导致运行期随机崩溃 |
| **系统关闭动画降级** | 严格遵循 [INTERACTION_SPEC.md](INTERACTION_SPEC.md#L52-L55)，所有形态切换与退场立即收敛终态，绝不因 `doOnEnd` 跳过而滞留窗口 |

---

## 10. 现有代码库演进映射与分期路线图

### 10.1 现有文件解耦切入点

| 现有文件 | 当前耦合现状 | 框架化重构目标 |
| --- | --- | --- |
| [ToolsInterface.kt](app/src/main/java/com/example/forphone/ToolsInterface.kt) | 硬编码 `EdgeAction`、`quickTools`、`Destination` 与 3 图标上限的 `MiniPhone` | 抽象 `ExtensionDescriptor` 与 `ExtensionRegistry`；`Destination` 支持参数化路由；`MiniPhone` 动态适配多工具（含 `+N` 溢出胶囊） |
| [LightOptions.kt](app/src/main/java/com/example/forphone/LightOptions.kt) | 侧栏显隐按 `SHOW_IN_SIDEBAR_*` 硬编码 | 抽离 `ExtensionPrefsStore`（按 `extensionId` 管理启停、进侧栏、固定首页、排序、权限），保留旧 Key 一次性平滑迁移 |
| [LightService.kt](app/src/main/java/com/example/forphone/LightService.kt) | 直接持有 3 个具体浮窗对象，手写 `setAllOverlaysHidden` 与通知拼接 | 抽象 `OverlayHostManager` 与 `ManagedOverlay` 接口；抓屏隐身、锁屏清理、前台保活与通知摘要全部遍历注册宿主自动聚合 |
| [LightSidebar.kt](app/src/main/java/com/example/forphone/LightSidebar.kt) | 封闭 `Page` 枚举 + 10 个构造业务回调 | 重构为通用 `SidebarSlotProvider`，统一承载内置与外部扩展的图标、运行点、174dp 内嵌面板与设置面快捷微调 |
| [MainActivity.kt](app/src/main/java/com/example/forphone/MainActivity.kt) | `Destination.Extensions` 为空占位，各工具状态字段分散在 Activity | 接入 `ExtensionRegistry` 状态流，路由至「扩展 Hub（含添加空间）」「模板向导」「导入审查」「通用详情与设置页」 |
| 现有三大浮窗 | [FloatingKeepAwake.kt](app/src/main/java/com/example/forphone/FloatingKeepAwake.kt) / [ReferenceOverlay.kt](app/src/main/java/com/example/forphone/ReferenceOverlay.kt) / [SnippetOverlay.kt](app/src/main/java/com/example/forphone/SnippetOverlay.kt) | 封装为 `BuiltInKeepAwakeExtension` 等第一方适配层注册进 `ExtensionRegistry`，同时抽取公共 `ManagedFloatingShell` 与 `TactileBinder` 供扩展引擎复用 |

### 10.2 推荐包结构（单模块内高内聚分包）

```text
app/src/main/java/com/example/forphone/
├── ext/
│   ├── model/         # ExtensionManifest, UiNode, SettingsSchema, PipePayload, ExtensionGuardrails
│   ├── registry/      # ExtensionRegistry, ExtensionInstaller, ExtensionPrefsStore, ExtensionDataStore
│   ├── template/      # TemplateCatalog, TemplateCompiler, EjectConverter (5 类官方模板)
│   ├── runtime/       # ExtensionSessionManager, ActionPipelineEngine, QuickJsSandboxRuntime, CapabilityGuard
│   ├── render/        # ComposeExtensionRenderer, OverlayViewRenderer, SurfaceDeriver
│   ├── host/          # OverlayHostManager, ManagedFloatingShell, BuiltInAdapters
│   └── ui/            # ExtensionsHub (添加空间 + 列表), TemplateWizard, ImportReview, ExtensionSettingsScreen
└── ... (现有核心文件逐步瘦身并委托给 ext/host)
```

### 10.3 分期落地路线图

| 阶段 | 里程碑目标 | 核心交付物 | 验收标准 |
| --- | --- | --- | --- |
| **Phase 0 · 宿主抽离与 Dogfooding** | 不改变任何现有用户体验，完成底层扩展内核抽离 | `ExtensionRegistry`、`ExtensionPrefsStore`、`OverlayHostManager`、`SidebarSlot`；三大内置工具迁入统一内核 | 现有常亮、抓屏参考图、分段浮块 100% 无回退；`LightService` 与 `LightSidebar` 去除硬编码业务回调 |
| **Phase 1 · 包协议 + 模板 + 动作链 + 双层设置** | 跑通「官方模板自建 + JSON/`.fpext` 导入导出 + 进侧栏运行」全链路 | Manifest v1 解析校验器、5 大官方模板、14 控件双端渲染器、`ActionPipelineEngine`、`ManagedFloatingShell`、完整设置页与侧栏设置面、添加扩展空间闭环 | 用户可零代码用模板新建工具、实时试跑、配置设置项、加入侧栏、脱离浮窗/胶囊，并导出为 `.fpext` 或 JSON 给另一台手机导入运行 |
| **Phase 2 · QuickJS 沙箱 + Eject + 安全熔断** | 释放深度自定义业务逻辑能力，建立生产级安全隔离与护栏观测 | QuickJS 运行时集成、`ctx` Bridge API、域名白名单网络、模板一键 Eject 展开、加密 `secret` 设置项、`ExtensionGuardrails` 熔断与诊断日志页 | 可运行含自定义计算/联网/状态管理的 JS 扩展；故意注入死循环或异常脚本不会导致侧栏卡死或崩溃，且诊断页可清晰定位原因 |
| **Phase 3 · 跨工具接力与生态增效** | 打通工具间协同，补齐高阶整理与创作效率 | `PipePayload` 跨工具接力（参考图/浮块/系统分享/设备预留）、侧栏情景分组/排序优化、内置「AI 生成扩展规范提示词」一键复制工具 | 抓屏参考图与分段浮块可直接调用匹配扩展完成接力闭环 |

---

## 11. 协议逐字段规格书（Schema Spec v1.0 · 专题 A）

> **本章双重用途**：① 作为 Android 端 `ExtensionInstaller`、`TemplateCompiler`、`ActionPipelineEngine` 与双端渲染器的精确实现契约；② 未来可直接提炼为 **「AI 生成 ForPhone 扩展」官方 Prompt 规范底本**，确保人工与 AI 生成的 JSON / `.fpext` 包一次通过校验。

### 11.1 `manifest.json` 逐字段规范

单文件轻扩展 JSON 与 `.fpext` ZIP 共享同一套顶层 Schema：**轻扩展可将 `settings` / `ui` / `actions` 直接内联在同文件对象内，`.fpext` 包则填写相对文件路径**（两者可无损互转）。

| 字段路径 | 类型 | 必填 | 默认值 | 校验约束 | 失败错误码 |
| --- | --- | --- | --- | --- | --- |
| `schemaVersion` | Int | 是 | — | 必须等于 `1` | `ERR_SCHEMA_UNSUPPORTED` |
| `apiVersion` | Int | 是 | — | `1..HOST_API_VERSION`（当前 `1`） | `ERR_API_TOO_NEW` |
| `id` | String | 是 | — | 正则 `^(user\.[a-z0-9_]{2,32}\|[a-z][a-z0-9_]*(\.[a-z0-9_]+){1,4})$`；外部包严禁以 `builtin.` 开头 | `ERR_ID_INVALID` / `ERR_ID_RESERVED` |
| `meta.name` | String | 是 | — | `1..16` 字符（推荐 ≤ 8 字，保证侧栏与胶囊小巧不截断） | `ERR_META_INVALID` / `WARN_COMPACT_NAME` |
| `meta.summary` | String | 是 | — | `1..48` 字符，一句话说明用途 | `ERR_META_INVALID` |
| `meta.version` | String | 是 | — | SemVer `^\d+\.\d+\.\d+$` | `ERR_VERSION_INVALID` |
| `meta.author` | String | 否 | `""` | `0..24` 字符 | `ERR_META_INVALID` |
| `meta.icon` | String | 是 | — | `preset:<name>` \| `asset:<path>` \| `emoji:<1 grapheme>`；资产路径不得越界且仅限 `.svg/.png/.webp` | `ERR_ICON_INVALID` |
| `meta.accentTint` | String | 否 | `"@purpleSoft"` | 语义 Token 或 `#RRGGBB` | `ERR_COLOR_INVALID` |
| `surfaces.sidebar.supported` | Boolean | 否 | `true` | 是否允许挂载至侧边栏 | — |
| `surfaces.sidebar.defaultShown` | Boolean | 否 | `true` | 首次安装时「同时加入侧边栏」的默认勾选态 | — |
| `surfaces.sidebar.invokeMode` | Enum | 否 | `"inline_panel"` | `direct_action` \| `inline_panel` \| `detached_overlay` \| `open_page` | `ERR_ENUM_INVALID` |
| `surfaces.sidebar.allowPinDetach` | Boolean | 否 | `true` | `inline_panel` 模式下顶栏是否显示脱离置顶图钉 | — |
| `surfaces.floating.supported` | Boolean | 否 | `true` | 是否支持独立悬浮窗（`direct_action` / `open_page` 可为 `false`） | — |
| `surfaces.floating.defaultWidthDp` | Int | 否 | `180` | 范围 `148..280`（超出自动钳位并提示 `WARN_COMPACT_WIDTH`） | `WARN_COMPACT_WIDTH` |
| `surfaces.floating.allowCapsule` | Boolean | 否 | `true` | 独立浮窗是否允许收窄为迷你胶囊 | — |
| `surfaces.floating.needsIme` | Boolean | 否 | `false` | 是否含需要软键盘的 `textInput`（供宿主预配按需焦点协议） | — |
| `surfaces.homeCard.supported` | Boolean | 否 | `true` | 是否允许用户勾选「固定到首页工作台」 | — |
| `surfaces.homeCard.defaultPinnedToHome` | Boolean | 否 | `false` | 首次安装默认**不占首页**，保持工作台清爽 | — |
| `capabilities` | Array | 否 | `[]` | 每项 `{ id, domains? }`；`id` 必在 7 项白名单内；`network.fetch` 必须提供精确 HTTPS 域名列表（v1 禁 `*` 与裸 IP） | `ERR_CAPABILITY_UNKNOWN` / `ERR_DOMAIN_INVALID` |
| `ioPorts.inputs` | Array<Enum> | 否 | `[]` | 子集：`["text", "image", "snippet", "url"]` | `ERR_ENUM_INVALID` |
| `ioPorts.outputs` | Array<Enum> | 否 | `[]` | 子集：`["text", "image", "snippet", "url"]` | `ERR_ENUM_INVALID` |
| `template` | Object | 否 | `null` | `{ id, ejected?: false, params?: {} }`；`id` 属于 5 类官方模板之一 | `ERR_TEMPLATE_UNKNOWN` |
| `entry` | Object | 否 | `{}` | `{ settings?: Path\|Obj, ui?: Path\|Obj, logic?: Path, actions?: Obj }`；非模板扩展至少提供 `ui` 或 `actions`/`logic` 之一 | `ERR_ENTRY_EMPTY` |

---

### 11.2 表达式绑定、语义色板与通用样式（`StyleSpec`）

#### 1. 安全插值与条件表达式（零 `eval`）
* **文本插值**：`{{state.key}}`、`{{settings.key}}`、`{{event.value}}`、`{{pipe.text}}`、`{{pipe.url}}`（支持 `.` 访问最多 3 层嵌套字段，缺省安全回退为空字符串）。
* **条件表达式**（用于 `visibleIf`、`enabledIf` 与动作链 `if`）：仅支持比较与布尔算子 `==`, `!=`, `>`, `>=`, `<`, `<=`, `&&`, `||`, `!` 及内置安全函数 `isEmpty(x)`、`isNotEmpty(x)`、`len(x)`。

#### 2. 语义颜色 Token（自动对齐 ForPhone 暖纸紫灰基调）
扩展颜色属性既可填语义 Token，也可填显式 `#RRGGBB` / `#AARRGGBB` 实现自由配色：
* 背景与表面：`@paper` (`#FBFAFF`)、`@page` (`#F6F6FA`)、`@lilac` (`#EEE8F6`)、`@purpleSoft` (`#EEEAF8`)、`@warmTint` (`#FFF0D8`)、`@coolTint` (`#E8EEFC`)、`@emeraldSoft` (`#DDF0E8`)、`@dangerSoft` (`#FCECEF`)、`@transparent`
* 前景与描边：`@accent` (`#5843A4`)、`@ink` (`#20212C`)、`@inkPanel` (`#342B42`)、`@secondary` (`#626571`)、`@line` (`#E7E5EE`)、`@emerald` (`#237A5B`)、`@danger` (`#8A3854`)、`@white` (`#FFFFFF`)

#### 3. 通用 `StyleSpec` 属性（所有 `UiNode` 共享）

| 属性 | 类型 | 说明与护栏 |
| --- | --- | --- |
| `bg` | ColorToken \| Hex | 背景填充色 |
| `borderColor` / `borderWidthDp` | Color / Float `0..2` | 细描边（默认 `0`） |
| `radiusDp` | Int `0..24` | 圆角；宿主自动按同心圆角原则不超过外框半径 |
| `paddingDp` | Int \| `[h, v]` \| `[l, t, r, b]` | 内边距，单边范围 `0..24` |
| `marginDp` | Int \| `[h, v]` \| `[l, t, r, b]` | 外边距，单边范围 `0..24` |
| `width` / `height` | `"fill"` \| `"wrap"` \| Int(dp) | 尺寸控制（明确像素范围 `1..420`） |
| `weight` | Float `0.1..10` | 仅在 `row` / `column` 直接子项生效 |
| `alpha` | Float `0..1` | 透明度（默认 `1.0`） |

---

### 11.3 `ui.json` 顶层结构与 14 个原生原子控件 Schema

#### 顶层结构（`UiRootSpec`）
```json
{
  "initialState": { "amount": "100", "result": "724.00" },
  "summary": {
    "isRunning": "{{isNotEmpty(state.result)}}",
    "badgeText": "¥{{state.result}}",
    "capsuleTitle": "汇率",
    "capsuleValue": "¥{{state.result}}",
    "capsuleAction": { "label": "复制", "event": "copy_result" }
  },
  "panel": { "type": "column", "children": [] },
  "capsule": null,
  "detail": null,
  "events": {
    "copy_result": [ { "op": "clipboard.copy", "text": "{{state.result}}" } ]
  }
}
```
* `capsule` 省略或为 `null` 时，宿主由 `summary` 自动派生标准 `150×38dp` 迷你胶囊；
* `detail` 省略或为 `null` 时，主应用详情页顶部工作区直接复用 `panel`。

#### 节点公共基础字段
每个 `UiNode` 均支持：`type`（必填）、`id`（交互节点必填，字母数字下划线）、`visibleIf`（可选条件表达式）、`style`（可选 `StyleSpec`）。

#### A. 布局容器（5 个核心 + 2 个辅助原语）

| `type` | 专有字段 | 说明 |
| --- | --- | --- |
| `column` | `gapDp` (Int `0..24`, 默 `6`), `align` (`start\|center\|end\|stretch`), `children` (`List<UiNode>`) | 纵向线性排列 |
| `row` | `gapDp` (Int `0..24`, 默 `6`), `verticalAlign` (`top\|center\|bottom`), `children` (`List<UiNode>`) | 横向线性排列 |
| `stack` | `contentAlign` (`topStart\|topCenter\|topEnd\|center\|bottomStart\|bottomCenter\|bottomEnd`), `children` | 层叠容器 |
| `card` | `elevated` (Boolean, 默 `false`), `onClick` (String?), `haptic` (`tap\|confirm\|tick`), `children` | 圆角卡片容器（默认 `@white` / `@paper` + `1dp @line`） |
| `scroll` | `maxHeightDp` (Int `60..420`, 默 `240`), `direction` (`vertical\|horizontal`), `children` | 可滚动区域（浮窗内自动优先响应内部滚动，防与外层拖拽冲突） |
| `spacer` *(辅助)* | `sizeDp` (Int `2..48`) 或 `weight` (Float) | 轻量占位间距 |
| `divider` *(辅助)* | `color` (Color, 默 `@line`), `thicknessDp` (Float `0.5..2`, 默 `1`), `insetDp` (Int `0..16`, 默 `0`) | 分隔线 |

#### B. 展示控件（4 个）

| `type` | 专有字段 | 说明与原生质感保障 |
| --- | --- | --- |
| `text` | `value` (String, 必填), `sizeSp` (`10..32`, 默 `13`), `weight` (`regular\|medium\|semibold\|bold`), `color` (默 `@ink`), `tabular` (Boolean, 默 `false`), `maxLines` (`1..20`, 默 `4`), `align` (`start\|center\|end`), `copyOnTap` (Boolean, 默 `false`) | `tabular=true` 强制 `tnum` 等宽数字防抖动；开启 `copyOnTap` 时点按即复制并触发原地小巧回执 |
| `badge` | `text` (String, 必填), `tone` (`accent\|neutral\|success\|warn\|danger\|custom`, 默 `accent`), `dot` (Boolean, 默 `false`), `tabular` (Boolean, 默 `false`) | 紧凑状态标签（`dot=true` 带轻量呼吸状态点） |
| `icon` | `source` (`preset:<name>` \| `asset:<path>`, 必填), `sizeDp` (`12..36`, 默 `18`), `tint` (Color?) | 矢量/位图图标 |
| `progress` | `value` (Float `0..1` 或表达式, 必填), `heightDp` (`2..8`, 默 `4`), `trackColor` (默 `@lilac`), `fillColor` (默 `@accent`), `animated` (Boolean, 默 `true`) | 原生强制 `scaleX` + `pivotX=0` 绘制，杜绝高频 `requestLayout` |

#### C. 交互控件（5 个核心 + 2 个宿主原生专有增强）

| `type` | 专有字段 | 触发事件 `event` 载荷与手感说明 |
| --- | --- | --- |
| `button` | `label` (String, 必填), `icon` (String?), `variant` (`primary\|soft\|ghost\|danger\|dark`, 默 `soft`), `size` (`xs\|sm\|md`, 默 `sm`), `enabledIf` (String?), `haptic` (`tap\|confirm\|stop\|tick`, 默 `tap`), `onClick` (String, 必填), `morphReceipt` (`{ text, tone?, durationMs? }`?) | 统一绑定 `TactileBinder` 零分配按压；配置 `morphReceipt` 后点击自动原地变形为 `✓ 已完成` 微反馈胶囊再弹簧复原 |
| `chipGroup` | `value` (绑定表达式, 必填), `options` (`List<{ value, label }>`, 2..8 项), `mode` (`single\|multi`, 默 `single`), `slidingPill` (Boolean, 默 `true`), `onChange` (String, 必填) | `event.value` 返回选中值（多选返回数组）；单选原生配备 `SnappyMicro` 共享滑动底块 |
| `toggle` | `checked` (Boolean 绑定, 必填), `label` (String?), `sublabel` (String?), `onChange` (String, 必填) | `event.value` 为 `Boolean`，自动触发 `Haptics.tick` |
| `slider` | `value` (Number 绑定, 必填), `min` (Float), `max` (Float), `step` (Float?), `showValue` (Boolean, 默 `true`), `format` (String?, 如 `"{{value}}%"`), `onChange` (String), `onCommit` (String?) | 滑动过 `step` 刻度节流触发 `Haptics.tick`；读数强制 `tnum` |
| `textInput` | `value` (String 绑定, 必填), `placeholder` (String?), `inputType` (`text\|number\|decimal\|multiline`, 默 `text`), `maxLength` (`1..2000`, 默 `300`), `maxLines` (`1..6`, 默 `1`), `clearable` (Boolean, 默 `true`), `onChange` (String), `onSubmit` (String?) | 悬浮态点击自动向 `OverlayHost` 申请移除 `FLAG_NOT_FOCUSABLE` 弹软键盘，点外部或按返回键立即归还焦点 |
| `wheelPicker` *(原生增强)* | `valueSeconds` (Int 绑定), `minSeconds` (`1`), `maxSeconds` (`359999`), `onChange` (String) | 直接复用 `EdgeClock` / `DurationWheels` 三轴滚轮与过格震动，专服务 `tpl.tracker_timer` 及计时扩展 |
| `countdown` *(原生增强)* | `deadlineEpochMs` (Long 绑定), `styleMode` (`flip\|compact`, 默 `compact`), `onExpire` (String?) | 宿主 UI 线程本地驱动读数与翻页动效（复用 `FlipCountdown`），规避 JS 高频定时轮询 |

---

### 11.4 `ActionPipeline` 全部动作原语规范（L1 零代码引擎）

每条事件对应一个有序 `ActionStep` 数组（单条链上限 **32 步**，禁止递归循环）；每步均支持可选 `"if": "<条件表达式>"` 控制是否执行。

| 分类 | `op` 名称 | 参数字段 | 所需权限 / 门控 | 行为说明 |
| --- | --- | --- | --- | --- |
| **状态** | `state.set` | `key`, `value` | 无 | 设置单个状态字段（支持表达式插值） |
| **状态** | `state.patch` | `values` (`Map<String, Any>`) | 无 | 批量合并更新多个状态字段 |
| **状态** | `state.toggle` | `key` | 无 | 对布尔状态取反 |
| **状态** | `state.inc` | `key`, `delta` (Number, 默 `1`), `min?`, `max?` | 无 | 数值增减并可选钳位 |
| **状态** | `state.reset` | `keys?` (`List<String>`) | 无 | 重置指定或全部状态至 `initialState` |
| **计算** | `math.eval` | `expr` (String), `decimals?` (Int `0..6`), `into` (stateKey) | 无 | 安全算术求值器（`+ - * / % ^ ()`、`round/floor/ceil/abs/min/max`），结果写入 `state[into]` |
| **文本** | `text.format` | `template` (String), `into` (stateKey) | 无 | 渲染插值模板并存入 `state[into]` |
| **文本** | `text.regexReplace` | `source`, `pattern`, `replacement`, `into` | 无 | 正则替换（内置 ReDoS 步数/耗时保护 ≤ 50ms） |
| **文本** | `text.trimSplit` | `source`, `delimiter`, `into` | 无 | 去空白并拆分为字符串数组（适合生成 `snippet`） |
| **宿主** | `clipboard.copy` | `text` | `clipboard.write` | 写入系统剪贴板 |
| **宿主** | `clipboard.read` | `into` (stateKey) | `clipboard.read` + **手势** | 读取当前剪贴板纯文本存入 `state[into]` |
| **宿主** | `ui.receipt` | `text`, `tone?` (`info\|success\|warn\|danger`), `durationMs?` (`900..3000`, 默 `1400`) | 无 | 弹出小巧玲珑原地微反馈胶囊（禁系统 Toast） |
| **宿主** | `ui.haptic` | `kind` (`tick\|tap\|confirm\|stop\|heavy`) | 无 | 触发对齐 `Haptics.kt` 的语义触觉 |
| **宿主** | `host.setCapsule` | `mode` (`expanded\|capsule\|toggle`) | 无 | 在保持当前坐标前提下切换独立浮窗展开/胶囊态 |
| **宿主** | `host.collapseSidebar` | — | 无 | 收起侧边栏抽屉恢复边缘把手 |
| **宿主** | `host.dismiss` | — | 无 | 平滑关闭当前扩展浮窗 |
| **外部** | `http.fetch` | `url`, `method?` (`GET\|POST`), `headers?`, `body?`, `jsonPath?`, `into`, `onErrorText?` | `network.fetch` (白名单域名) | 经宿主代理发 HTTPS 请求；`headers` 允许 `{{secret.key}}` 由宿主安全代注，脚本/状态不可见明文 |
| **外部** | `intent.openUrl` | `url` | `intent.launch` + **手势** | 仅允许 `https://` 或白名单 Scheme 跳转 |
| **接力** | `pipe.emit` | `port` (`text\|snippet\|url`), `data`, `target?` (`auto\|snippet_blocks\|chooser`) | 无 | 向分段浮块、匹配下游扩展或选择器投递跨工具数据 |

---

### 11.5 `settings.json` 逐字段规格

```json
{
  "sections": [
    {
      "title": "分组标题（1..16 字）",
      "footerHint": "可选底部小巧说明（≤ 48 字）",
      "items": [ ...SettingItemSpec ]
    }
  ]
}
```

| `type` | 必填字段 | 可选专有字段 | 允许 `quickInSidebar` | 说明 |
| --- | --- | --- | --- | --- |
| `toggle` | `key`, `label`, `default` (Bool) | `description` | 是 | 标准开关 |
| `slider` | `key`, `label`, `default`, `min`, `max` | `step`, `format`, `description` | 是 | 数值滑杆（带过格震动） |
| `segmented` | `key`, `label`, `default`, `options` (2..4 项) | `description` | 是 | 分段胶囊（`{ value, label }`） |
| `select` | `key`, `label`, `default`, `options` (2..20 项) | `description` | 否 | 单选列表 |
| `text` | `key`, `label`, `default` (String) | `placeholder`, `maxLength`, `description` | 否 | 普通文本配置 |
| `number` | `key`, `label`, `default` (Number) | `min`, `max`, `decimals`, `placeholder` | 是 | 数值输入框（自动弹出数字键盘） |
| `secret` | `key`, `label` | `placeholder`, `description` | **禁止** | 本机加密存储，导出自动剥离，禁止出现在侧栏公共屏设置面（触发 `ERR_SECRET_IN_SIDEBAR`） |
| `action` | `key`, `label`, `onClick` (eventId) | `description`, `tone` (`accent\|danger`) | 是 | 触发自定义配置动作（如「刷新汇率」「恢复出厂预设」） |

* **侧栏设置面数量规则**：全局按声明顺序最多取前 **3 个** `quickInSidebar: true` 项，超出部分忽略并在校验时发出 `WARN_SIDEBAR_SETTINGS_TRUNCATED`。

---

### 11.6 静态校验错误码与「小巧玲珑」建议码表

导入或保存扩展时，校验器统一输出结构化报告 `ValidationReport(errors, warnings)`，每条附带精确 `jsonPath`（如 `ui.panel.children[2].type`），便于用户或 AI 秒级定位修改：

#### 阻断级错误（`ERR_*` — 拒绝安装/运行）
* `ERR_JSON_SYNTAX`：JSON 语法错误（附行列号）
* `ERR_ZIP_SLIP` / `ERR_ZIP_BOMB`：`.fpext` 含非法路径穿越或解压体积超限
* `ERR_SIZE_EXCEEDED`：包体或单文件超过当前 `ExtensionGuardrails` 限额
* `ERR_SCHEMA_UNSUPPORTED` / `ERR_API_TOO_NEW`：协议版本或宿主 API 版本高于当前 App
* `ERR_ID_INVALID` / `ERR_ID_RESERVED`：扩展 ID 格式非法或冒用 `builtin.` 前缀
* `ERR_UNKNOWN_WIDGET` / `ERR_UNKNOWN_OP`：使用了未定义的控件 `type` 或动作 `op`
* `ERR_TREE_LIMIT`：UI 树超过当前节点总数（120）或嵌套深度（8）上限
* `ERR_CAPABILITY_UNDECLARED`：动作链调用了未在 `manifest.capabilities` 中声明的能力（如未声明 `clipboard.read` 却调用读取）
* `ERR_DOMAIN_INVALID`：联网能力包含泛通配符 `*`、非 HTTPS 协议或裸 IP
* `ERR_SECRET_IN_SIDEBAR`：将 `secret` 敏感字段错误标记为 `quickInSidebar: true`

#### 「小巧玲珑」建议级提示（`WARN_*` — 温和引导，不阻断安装）
* `WARN_COMPACT_NAME`：名称超过 8 字，提示“简短名称在侧栏和迷你胶囊里更小巧清晰”
* `WARN_COMPACT_WIDGET_COUNT`：单个面板内交互/展示节点超过 18 个，提示“控件偏多，精简后会更适合跨应用随手操作”
* `WARN_COMPACT_WIDTH`：`defaultWidthDp` 超出 `148..280` 建议区间，已自动收敛至小巧范围
* `WARN_SIDEBAR_SETTINGS_TRUNCATED`：`quickInSidebar` 超过 3 项，仅保留前 3 项进侧栏设置面
* `WARN_MISSING_SUMMARY`：支持悬浮胶囊但未定义 `summary`，宿主将回退显示仅含扩展名的默认胶囊

---

### 11.7 完整端到端单文件 JSON 示例（零 JS · 开箱即跑）

以下示例完整演示一个 **单文件轻扩展 JSON**（无需 `logic.js`，用户复制粘贴进「添加扩展 → 从剪贴板导入」即可安装、调参、进侧栏、脱离浮窗/胶囊、一键复制到剪贴板或送入「分段浮块」）：

```json
{
  "schemaVersion": 1,
  "apiVersion": 1,
  "id": "user.quick_fx",
  "meta": {
    "name": "汇率速算",
    "summary": "小巧悬浮换算器，输入金额即出结果并一键复制",
    "version": "1.0.0",
    "author": "ForPhone",
    "icon": "preset:calculator",
    "accentTint": "#ECE7F9"
  },
  "surfaces": {
    "sidebar": {
      "supported": true,
      "defaultShown": true,
      "invokeMode": "inline_panel",
      "allowPinDetach": true
    },
    "floating": {
      "supported": true,
      "defaultWidthDp": 182,
      "allowCapsule": true,
      "needsIme": true
    },
    "homeCard": {
      "supported": true,
      "defaultPinnedToHome": false
    }
  },
  "capabilities": [
    { "id": "clipboard.write" },
    { "id": "storage.local" }
  ],
  "ioPorts": {
    "inputs": ["text"],
    "outputs": ["text", "snippet"]
  },
  "entry": {
    "settings": {
      "sections": [
        {
          "title": "换算基准",
          "items": [
            {
              "key": "rate",
              "type": "number",
              "label": "汇率（1 外币 = 人民币）",
              "default": 7.24,
              "min": 0.0001,
              "max": 100000,
              "decimals": 4,
              "quickInSidebar": true
            },
            {
              "key": "precision",
              "type": "segmented",
              "label": "结果小数位",
              "default": 2,
              "options": [
                { "value": 0, "label": "整数" },
                { "value": 2, "label": "2位" }
              ],
              "quickInSidebar": true
            }
          ]
        }
      ]
    },
    "ui": {
      "initialState": {
        "amount": "100",
        "result": "724.00"
      },
      "summary": {
        "isRunning": "{{isNotEmpty(state.result)}}",
        "badgeText": "¥{{state.result}}",
        "capsuleTitle": "汇率",
        "capsuleValue": "¥{{state.result}}",
        "capsuleAction": { "label": "复制", "event": "copy_result" }
      },
      "panel": {
        "type": "column",
        "gapDp": 7,
        "children": [
          {
            "type": "textInput",
            "id": "input_amount",
            "value": "{{state.amount}}",
            "placeholder": "输入外币金额",
            "inputType": "decimal",
            "onChange": "recalc"
          },
          {
            "type": "chipGroup",
            "id": "quick_preset",
            "value": "{{state.amount}}",
            "options": [
              { "value": "10", "label": "10" },
              { "value": "50", "label": "50" },
              { "value": "100", "label": "100" }
            ],
            "onChange": "pick_preset"
          },
          {
            "type": "card",
            "style": { "bg": "@lilac", "radiusDp": 10, "paddingDp": [10, 8] },
            "children": [
              {
                "type": "row",
                "verticalAlign": "center",
                "children": [
                  {
                    "type": "text",
                    "value": "¥ {{state.result}}",
                    "sizeSp": 16,
                    "weight": "semibold",
                    "color": "@accent",
                    "tabular": true,
                    "copyOnTap": true,
                    "style": { "weight": 1 }
                  },
                  {
                    "type": "badge",
                    "text": "×{{settings.rate}}",
                    "tone": "neutral",
                    "tabular": true
                  }
                ]
              }
            ]
          },
          {
            "type": "row",
            "gapDp": 6,
            "children": [
              {
                "type": "button",
                "id": "btn_copy",
                "label": "复制",
                "variant": "primary",
                "size": "sm",
                "haptic": "confirm",
                "style": { "weight": 1 },
                "onClick": "copy_result",
                "morphReceipt": { "text": "✓ 已复制", "tone": "success", "durationMs": 1300 }
              },
              {
                "type": "button",
                "id": "btn_snippet",
                "label": "存浮块",
                "variant": "soft",
                "size": "sm",
                "haptic": "tap",
                "style": { "weight": 1 },
                "onClick": "send_to_snippet"
              }
            ]
          }
        ]
      },
      "events": {
        "recalc": [
          { "op": "state.set", "key": "amount", "value": "{{event.value}}" },
          {
            "op": "math.eval",
            "if": "isNotEmpty(state.amount)",
            "expr": "{{state.amount}} * {{settings.rate}}",
            "decimals": "{{settings.precision}}",
            "into": "result"
          },
          {
            "op": "state.set",
            "if": "isEmpty(state.amount)",
            "key": "result",
            "value": "0"
          }
        ],
        "pick_preset": [
          { "op": "state.set", "key": "amount", "value": "{{event.value}}" },
          {
            "op": "math.eval",
            "expr": "{{state.amount}} * {{settings.rate}}",
            "decimals": "{{settings.precision}}",
            "into": "result"
          }
        ],
        "copy_result": [
          { "op": "clipboard.copy", "text": "{{state.result}}" }
        ],
        "send_to_snippet": [
          {
            "op": "pipe.emit",
            "port": "snippet",
            "target": "snippet_blocks",
            "data": ["{{state.amount}} → ¥{{state.result}}（汇率 {{settings.rate}}）"]
          },
          { "op": "ui.receipt", "text": "已送入分段浮块", "tone": "success" }
        ]
      }
    }
  }
}
```

---

## 12. Phase 0 宿主重构 Kotlin 接口契约与迁移方案（专题 C）

> **本章目标**：给出可直接用于编写 Kotlin 代码的 Phase 0 底层接口契约与平滑迁移步骤。Phase 0 完成后，现有「屏幕常亮」「悬浮参考图」「分段浮块」全部作为第一方扩展跑在统一宿主内核上，**对外零功能退化、零新增第三方依赖**；此后进入 Phase 1 接入外部扩展时，`LightService` 与 `LightSidebar` 主干代码基本无需再改动。

### 12.1 Phase 0 工程约束与内置 ID 保留表

* **零新增依赖**：完全复用现有 Kotlin 2.0 + Android SDK + `kotlinx.coroutines.flow` + `org.json`，不引入额外路由库或 DI 框架。
* **单一真相源**：消除分散在 [MainActivity.kt](app/src/main/java/com/example/forphone/MainActivity.kt#L75-L77)、[LightOptions.kt](app/src/main/java/com/example/forphone/LightOptions.kt#L22-L31) 和 [ToolsInterface.kt](app/src/main/java/com/example/forphone/ToolsInterface.kt#L67-L83) 中的多份工具列表与布尔状态，统一收口到 `ExtensionRegistry` + `ExtensionPrefsStore`。
* **第一方内置扩展固定 ID**：

| 现有 `EdgeAction` | 统一 `ExtensionId` | 侧栏默认形态 | 预留跨工具接力端口 |
| --- | --- | --- | --- |
| `EdgeAction.KeepAwake` | `builtin.keep_awake` | `InlinePanel`（支持图钉脱离 & 胶囊） | 无 |
| `EdgeAction.ReferenceImage` | `builtin.reference_image` | `InlinePanel`（支持抓屏/选图贴屏） | `outputs = [image]` |
| `EdgeAction.SnippetBlocks` | `builtin.snippet_blocks` | `DetachedOverlay`（0 块直出 / 多块管理面板） | `inputs = [text, snippet]`, `outputs = [text, snippet]` |

---

### 12.2 核心 Kotlin 接口契约（`com.example.forphone.ext.*`）

#### A. 扩展元数据与生命周期摘要（`ext/model/ExtensionContracts.kt`）

```kotlin
package com.example.forphone.ext.model

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color

@JvmInline
internal value class ExtensionId(val raw: String) {
    val isBuiltIn: Boolean get() = raw.startsWith("builtin.")
}

internal enum class ExtensionOrigin { BuiltIn, Template, Imported }

internal enum class SidebarInvokeMode {
    DirectAction,     // 点击即执行 + 收起侧栏 + 微胶囊回执
    InlinePanel,      // 在侧栏 174dp 内嵌面板展开（可脱离置顶）
    DetachedOverlay,  // 直接呼出/聚焦独立浮窗或胶囊
    OpenPage          // 跳转主应用内扩展页
}

internal enum class ExtensionLifecycleState {
    Installed, Enabled, Active, Suspended, Faulted
}

internal enum class PipePortType { Text, Image, Snippet, Url }

internal enum class ReceiptTone { Info, Success, Warn, Danger }

internal sealed interface ExtensionIconSpec {
    data class Drawable(@DrawableRes val resId: Int) : ExtensionIconSpec
    data class Preset(val name: String) : ExtensionIconSpec
    data class AssetFile(val relativePath: String) : ExtensionIconSpec
    data class Emoji(val glyph: String) : ExtensionIconSpec
}

internal data class ExtensionSurfaceSpec(
    val sidebarSupported: Boolean = true,
    val defaultShownInSidebar: Boolean = true,
    val sidebarInvokeMode: SidebarInvokeMode = SidebarInvokeMode.InlinePanel,
    val allowPinDetach: Boolean = true,
    val floatingSupported: Boolean = true,
    val defaultWidthDp: Int = 180,
    val allowCapsule: Boolean = true,
    val needsIme: Boolean = false,
    val homeCardSupported: Boolean = true,
    val defaultPinnedToHome: Boolean = false
)

internal data class ExtensionDescriptor(
    val id: ExtensionId,
    val origin: ExtensionOrigin,
    val name: String,
    val summary: String,
    val version: String,
    val icon: ExtensionIconSpec,
    val sidebarIcon: ExtensionIconSpec = icon,
    val accentTint: Color,
    val surfaces: ExtensionSurfaceSpec,
    val inputPorts: Set<PipePortType> = emptySet(),
    val outputPorts: Set<PipePortType> = emptySet()
)

internal data class ExtensionRuntimeSummary(
    val state: ExtensionLifecycleState = ExtensionLifecycleState.Enabled,
    val isRunning: Boolean = false,
    val badgeText: String? = null,
    val capsuleTitle: String? = null,
    val capsuleValue: String? = null,
    val notificationLabel: String? = null,
    val notificationHint: String? = null,
    val lastErrorSummary: String? = null
)
```

#### B. 统一偏好存储与旧 Key 幂等迁移（`ext/registry/ExtensionPrefsStore.kt`）

```kotlin
package com.example.forphone.ext.registry

import android.content.Context
import com.example.forphone.ext.model.ExtensionId
import kotlinx.coroutines.flow.StateFlow

internal data class ExtensionPrefsSnapshot(
    val enabledIds: Set<ExtensionId>,
    val sidebarVisibleIds: Set<ExtensionId>,
    val homePinnedIds: Set<ExtensionId>,
    val sidebarOrder: List<ExtensionId>
)

internal interface ExtensionPrefsStore {
    val snapshot: StateFlow<ExtensionPrefsSnapshot>

    /** App/Service 启动时调用一次，幂等迁移旧版 SharedPreferences Key */
    fun ensureMigrated(context: Context)

    fun isEnabled(id: ExtensionId): Boolean
    fun setEnabled(context: Context, id: ExtensionId, enabled: Boolean)

    fun isShownInSidebar(id: ExtensionId): Boolean
    fun setShownInSidebar(context: Context, id: ExtensionId, shown: Boolean)

    fun isPinnedToHome(id: ExtensionId): Boolean
    fun setPinnedToHome(context: Context, id: ExtensionId, pinned: Boolean)

    fun moveSidebarOrder(context: Context, fromIndex: Int, toIndex: Int)

    /** 首次安装新扩展时按 manifest 默认值初始化偏好 */
    fun initializeDefaultsIfAbsent(
        context: Context,
        id: ExtensionId,
        defaultSidebar: Boolean,
        defaultHomePinned: Boolean
    )

    /** 卸载扩展时清理全部偏好项与排序记录 */
    fun removePrefs(context: Context, id: ExtensionId)
}
```

##### 旧偏好 Key 无损迁移规则（仅执行一次，由哨兵键 `ext_prefs_migrated_v1` 保护）

| 旧键（`light_options`） | 迁移目标 | 默认值 / 兼容策略 |
| --- | --- | --- |
| `sidebar_show_light` | `ext_sidebar_builtin.keep_awake` | 继承原布尔值（默认 `true`）；同时 `homePinned = true` |
| `sidebar_show_reference` | `ext_sidebar_builtin.reference_image` | 继承原布尔值（默认 `true`）；同时 `homePinned = true` |
| `sidebar_show_snippet` | `ext_sidebar_builtin.snippet_blocks` | 继承原布尔值（默认 `true`）；同时 `homePinned = true` |
| *(新增)* | `ext_sidebar_order_v1` | 初始化为 `["builtin.keep_awake","builtin.reference_image","builtin.snippet_blocks"]` |
| `durationSeconds` / `showSidebar` / `leftEdge` / `edgeOffsetY_65` / `saved_snippet_blocks_v1` | **保持原键不变** | 避免老版本覆盖安装丢配置与已有分段浮块 |

#### C. 悬浮层统一托管契约（`ext/host/OverlayHostManager.kt`）

彻底取代 [LightService.kt](app/src/main/java/com/example/forphone/LightService.kt#L76-L80) 对具体浮窗对象的硬编码持有与散落的隐藏/通知逻辑：

```kotlin
package com.example.forphone.ext.host

import android.app.Notification
import android.content.Context
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.model.ExtensionRuntimeSummary

internal interface ManagedOverlay {
    val extensionId: ExtensionId

    /** 是否处于运行态（影响前台服务保活、通知栏汇总与侧栏圆点） */
    val isActive: Boolean

    /** 是否以独立展开浮窗驻留屏幕（用于并发上限 LRU 判断） */
    val isExpandedFloatingWindow: Boolean

    /** 最近一次用户交互时间戳（SystemClock.uptimeMillis），供并发超限收窄排序 */
    val lastInteractionUptimeMs: Long

    /** 抓屏瞬间由 LightService 统一隐藏所有浮层，确保截图纯净 */
    fun setTemporarilyHidden(hidden: Boolean)

    /** 并发浮窗触顶时，尝试将自身平滑收窄为迷你胶囊；不支持胶囊则返回 false */
    fun collapseToCapsule(): Boolean = false

    /** 响应 Service.refresh() 同步最新状态到窗口 */
    fun syncFromHost(context: Context, canDrawOverlays: Boolean)

    /** 响应 ACTION_SCREEN_OFF（如常亮自动结束并释锁，浮块保持数据） */
    fun onScreenOff(context: Context)

    /** 系统撤销悬浮窗权限时的安全清理 */
    fun onOverlayPermissionRevoked(context: Context)

    /** Service 销毁或扩展卸载时的立即清理，确保零僵尸窗口 */
    fun releaseImmediate()

    /** 返回当前运行摘要与可选通知栏快捷操作 */
    fun runtimeSummary(): ExtensionRuntimeSummary
    fun notificationActions(context: Context): List<Notification.Action> = emptyList()
}

internal class OverlayHostManager(
    private val maxExpandedFloating: Int = ExtensionGuardrails.MAX_CONCURRENT_FLOATING
) {
    private val overlays = linkedMapOf<ExtensionId, ManagedOverlay>()

    fun register(overlay: ManagedOverlay) { overlays[overlay.extensionId] = overlay }
    fun unregister(id: ExtensionId) { overlays.remove(id)?.releaseImmediate() }
    fun get(id: ExtensionId): ManagedOverlay? = overlays[id]

    fun setAllTemporarilyHidden(hidden: Boolean) {
        overlays.values.forEach { it.setTemporarilyHidden(hidden) }
    }

    fun hasAnyActive(): Boolean = overlays.values.any { it.isActive }

    /** 当新独立浮窗展开时调用：超出上限则自动将最久未交互的可收窄浮窗平滑折叠为胶囊 */
    fun enforceConcurrentFloatingLimit(incomingId: ExtensionId): ExtensionId? {
        val expanded = overlays.values
            .filter { it.extensionId != incomingId && it.isExpandedFloatingWindow }
            .sortedBy { it.lastInteractionUptimeMs }
        if (expanded.size < maxExpandedFloating) return null
        val victim = expanded.firstOrNull { it.collapseToCapsule() }
        return victim?.extensionId
    }

    fun syncAll(context: Context, canDrawOverlays: Boolean) {
        overlays.values.forEach { it.syncFromHost(context, canDrawOverlays) }
    }

    fun dispatchScreenOff(context: Context) {
        overlays.values.forEach { it.onScreenOff(context) }
    }

    fun dispatchPermissionRevoked(context: Context) {
        overlays.values.forEach { it.onOverlayPermissionRevoked(context) }
    }

    fun releaseAll() {
        overlays.values.forEach { it.releaseImmediate() }
        overlays.clear()
    }

    fun activeSummaries(): List<ExtensionRuntimeSummary> =
        overlays.values.map { it.runtimeSummary() }.filter { it.isRunning }

    fun collectNotificationActions(context: Context, maxActions: Int = 3): List<Notification.Action> =
        overlays.values.flatMap { it.notificationActions(context) }.take(maxActions)
}
```

#### D. 侧边栏通用槽位契约（`ext/host/SidebarSlotProvider.kt`）

将 [LightSidebar.kt](app/src/main/java/com/example/forphone/LightSidebar.kt#L41-L100) 的 10 个写死业务回调与 7 态 `Page` 枚举，彻底收敛为 **4 态通用状态机**：
* `GRIP`（收起贴边）
* `TOOLS`（窄工具列 ↔ 设置面翻页）
* `PANEL(extensionId: ExtensionId, isSettingsFace: Boolean)`（174dp 通用面板容器）
* `RECEIPT(text: String, tone: ReceiptTone)`（小巧微反馈回执胶囊）

```kotlin
package com.example.forphone.ext.host

import android.content.Context
import android.view.View
import com.example.forphone.ext.model.ExtensionDescriptor
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.model.ReceiptTone

internal interface SidebarHostCallbacks {
    fun openInlinePanel(extensionId: ExtensionId, isSettingsFace: Boolean = false)
    fun showReceipt(text: String, tone: ReceiptTone = ReceiptTone.Success, durationMs: Long = 1400L)
    fun backToTools()
    fun collapseSidebar()
    fun detachCurrentPanelToFloating(extensionId: ExtensionId, screenX: Int, screenY: Int)
    fun openAppRoute(serializedRoute: String)
    fun requestServiceRefresh()
}

internal interface SidebarSlotProvider {
    val descriptor: ExtensionDescriptor

    fun isRunning(): Boolean

    /** 点击「工具面」图标 */
    fun onToolFaceClick(context: Context, host: SidebarHostCallbacks)

    /** 点击「设置面」齿轮角标图标；无快捷设置项时默认跳转主应用完整设置页 */
    fun onSettingsFaceClick(context: Context, host: SidebarHostCallbacks) {
        if (hasQuickSettings()) {
            host.openInlinePanel(descriptor.id, isSettingsFace = true)
        } else {
            host.collapseSidebar()
            host.openAppRoute(AppRoute.ExtensionDetail(descriptor.id).encode())
        }
    }

    fun hasQuickSettings(): Boolean = false

    /** 构造 174dp 侧栏内嵌交互面板（isSettingsFace=false）或快捷设置面板（true） */
    fun buildPanelView(
        context: Context,
        isSettingsFace: Boolean,
        host: SidebarHostCallbacks
    ): View? = null

    /** 面板被收起或切换走时释放临时监听/计时器（如常亮秒级刷新） */
    fun onPanelDetachedFromSidebar() {}
}
```

#### E. 参数化路由与统一注册中心（`ext/registry/ExtensionRegistry.kt`）

为无缝兼容 [MainActivity.kt](app/src/main/java/com/example/forphone/MainActivity.kt#L202) 现有的 `ArrayList<String>` `rememberSaveable` 返回栈，定义零依赖可序列化路由 `AppRoute`：

```kotlin
package com.example.forphone.ext.host

import com.example.forphone.ext.model.ExtensionId

internal sealed interface AppRoute {
    fun encode(): String

    data object Tools : AppRoute { override fun encode() = "tab:tools" }
    data object Devices : AppRoute { override fun encode() = "tab:devices" }
    data object Extensions : AppRoute { override fun encode() = "tab:extensions" }
    data object Layout : AppRoute { override fun encode() = "sys:layout" }
    data object Settings : AppRoute { override fun encode() = "sys:settings" }

    data class ExtensionDetail(val id: ExtensionId) : AppRoute {
        override fun encode() = "ext:detail:${id.raw}"
    }
    data class ExtensionCreateWizard(val templateId: String? = null) : AppRoute {
        override fun encode() = "ext:create:${templateId.orEmpty()}"
    }
    data class ExtensionImportReview(val draftId: String) : AppRoute {
        override fun encode() = "ext:import:$draftId"
    }
    data class ExtensionCustomize(val id: ExtensionId) : AppRoute {
        override fun encode() = "ext:customize:${id.raw}"
    }
    data class ExtensionDiagnostics(val id: ExtensionId) : AppRoute {
        override fun encode() = "ext:diag:${id.raw}"
    }

    companion object {
        fun decode(raw: String): AppRoute = when {
            raw == "tab:tools" || raw == "Tools" -> Tools
            raw == "tab:devices" || raw == "Devices" -> Devices
            raw == "tab:extensions" || raw == "Extensions" -> Extensions
            raw == "sys:layout" || raw == "Layout" -> Layout
            raw == "sys:settings" || raw == "Settings" -> Settings
            raw == "Timer" -> ExtensionDetail(ExtensionId("builtin.keep_awake"))
            raw == "Reference" -> ExtensionDetail(ExtensionId("builtin.reference_image"))
            raw == "Snippets" -> ExtensionDetail(ExtensionId("builtin.snippet_blocks"))
            raw.startsWith("ext:detail:") -> ExtensionDetail(ExtensionId(raw.removePrefix("ext:detail:")))
            raw.startsWith("ext:create:") -> ExtensionCreateWizard(raw.removePrefix("ext:create:").ifEmpty { null })
            raw.startsWith("ext:import:") -> ExtensionImportReview(raw.removePrefix("ext:import:"))
            raw.startsWith("ext:customize:") -> ExtensionCustomize(ExtensionId(raw.removePrefix("ext:customize:")))
            raw.startsWith("ext:diag:") -> ExtensionDiagnostics(ExtensionId(raw.removePrefix("ext:diag:")))
            else -> Tools
        }
    }
}
```

> **向前兼容亮点**：`decode()` 同时兼容旧枚举名（`Tools / Timer / Reference / Snippets`），进程重建恢复状态绝不崩溃。

---

### 12.3 三大内置工具 Dogfooding 适配清单

Phase 0 **不重写**现有核心业务逻辑（`EdgeClock`、`FlipCountdown`、`ReferenceCropActivity`、`SnippetStore` 全部原样复用），仅各包一层轻量适配器接入统一宿主：

| 内置适配器类 | 包装的现有类 | `ManagedOverlay` 适配要点 | `SidebarSlotProvider` 适配要点 |
| --- | --- | --- | --- |
| **`BuiltInKeepAwakeAdapter`** | `FloatingKeepAwake` + `WakeLock` 会话 | 接管 WakeLock 计时与 `FloatingKeepAwake.sync`；`onScreenOff` 结束计时释锁；`collapseToCapsule` 切为 `CAPSULE`；提供通知栏 `+5 分钟` / `结束常亮` 动作 | `hasQuickSettings() = true`（设置面复用原 `DEFAULT` 默认时长滚轮，**直接验证双层设置协议**）；工具面复用原 `TIMER` 面板，脱离时调用 `FloatingKeepAwake.showDetached` |
| **`BuiltInReferenceAdapter`** | `ReferenceOverlay` + `ReferenceStore` | 接管 `ReferenceStore.activeBitmap` 与 `ReferenceOverlay.sync`；抓屏时由 `OverlayHostManager` 统一隐身；提供通知栏 `关闭参考图` 动作 | 工具面复用原 `referencePanel()`（抓当前屏 / 选相册图 / 重裁 / 关闭） |
| **`BuiltInSnippetAdapter`** | `SnippetOverlayManager` + `SnippetStore` | 接管 `SnippetStore.overlayVisible` 与多块窗口同步；`collapseToCapsule` 收窄当前展开浮块；提供通知栏 `收起浮块` 动作 | 0 块时 `onToolFaceClick` 直接收起侧栏并呼出空白块；≥1 块时展开原 `snippetsPanel()` |

* **顺带抽离的公共基础组件**：将 `LightSidebar`、`FloatingKeepAwake`、`SnippetOverlay` 中三处复制的 `bindTactile` / `shape` 合并抽取为独立工具 `TactileBinder.kt`（对齐 [INTERACTION_SPEC.md](INTERACTION_SPEC.md#L145-L152) 场景 8），同时为 Phase 1 的 `OverlayViewRenderer` 奠定统一按压手感。

---

### 12.4 Phase 0 渐进式实施步骤（5 步小步可编译交付）

为确保每一步改动都小而可控、可随时跑单测与真机验证，按以下 5 步依次推进：

1. **Step 1 · 模型、护栏常量与偏好存储**
   * 新建 `ext/model/ExtensionContracts.kt`、`ExtensionGuardrails.kt`、`ext/registry/ExtensionPrefsStore.kt`。
   * 在 [ExampleUnitTest.kt](app/src/test/java/com/example/forphone/ExampleUnitTest.kt) 增加旧偏好 Key 幂等迁移、侧栏排序重排、`AppRoute` 编解码单元测试。
2. **Step 2 · 统一注册中心与主应用解耦**
   * 新建 `ExtensionRegistry.kt`，注册三大内置 `ExtensionDescriptor`。
   * 改造 [MainActivity.kt](app/src/main/java/com/example/forphone/MainActivity.kt) 返回栈改用 `AppRoute`，`LayoutDetail` 与 `MiniPhone`（[ToolsInterface.kt](app/src/main/java/com/example/forphone/ToolsInterface.kt#L928-L1065)）全面改为订阅 `ExtensionRegistry + ExtensionPrefsStore`（支持动态图标数量与 `+N` 溢出指示）。
3. **Step 3 · `OverlayHostManager` 与 `LightService` 瘦身**
   * 新建 `OverlayHostManager.kt` 与三个 `BuiltIn*Overlay` 适配器。
   * 重构 [LightService.kt](app/src/main/java/com/example/forphone/LightService.kt)，将 `setAllOverlaysHidden`、`hasAnyActiveFeature`、`screenOff`、`overlayChanged` 与通知栏聚合全部委托给 `OverlayHostManager`。
4. **Step 4 · `SidebarSlotProvider`、`TactileBinder` 与 `LightSidebar` 瘦身**
   * 抽取公共 `TactileBinder.kt`。
   * 将 [LightSidebar.kt](app/src/main/java/com/example/forphone/LightSidebar.kt) 重构为 4 态通用壳，彻底删除构造函数中 10 个硬编码业务回调，三大内置工具通过 `SidebarSlotProvider` 注入。
5. **Step 5 · Phase 0 零回归验收门禁（QA Gate）**
   * [ ] **覆盖升级无损**：模拟旧版 `SharedPreferences` 已关闭某一侧栏工具并修改了 `65%` 高度与分段浮块内容，升级迁移后全部状态 100% 保留。
   * [ ] **常亮并发不退化**：侧栏开启常亮 → 点图钉脱离 / 切迷你胶囊 → 边缘细条立即恢复可用，同时呼出参考图与分段浮块互不干扰。
   * [ ] **抓屏纯净度**：同时开着常亮浮窗、参考图、分段浮块与侧栏把手时触发「抓当前屏」，所有浮层同步隐身，成图零穿帮，结束后全部自动恢复。
   * [ ] **分段浮块焦点与合并**：输入文字正常弹起软键盘，点外部或按返回键立刻释放焦点；拖入目标块正确生成 `一、二、三、` 编号。
   * [ ] **侧栏双面翻转**：横滑翻到设置面点击「屏幕常亮」仍可正常修改默认时长，点击其他未声明快捷设置的工具可平滑跳转应用详情页。
   * [ ] **权限与锁屏安全**：锁屏后常亮唤醒锁正确释放；在系统设置关闭悬浮窗权限后所有浮层与服务无崩溃、无残留窗口。
   * [ ] **编译与单测通过**：`.\gradlew.bat testDebugUnitTest assembleDebug` 全绿。
