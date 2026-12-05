# AppCompat 与 ViewBinding

> 合并 AppCompat 装配与 ViewBinding 视图绑定。

## 第一章 AppCompat 装配

**Q1: [learning] 继承 AppCompatActivity 之后，setContentView 的实际执行路径与裸 Activity 有什么不同？**

AppCompatActivity 把窗口装饰、控件膨胀与着色全部委托给 AppCompatDelegateImpl：setContentView 先由 delegate 装出一层可定制的 subDecor，把框架 decor 里的 android.R.id.content 掉包成 subDecor 自己的内容容器，之后应用布局实际挂在这层容器里——这就是“继承即获得全套装配”的机制含义。

setContentView 全链六步：

1. **主题翻标志**：读取主题属性决定 subDecor 形态（是否带 ActionBar、是否窗口浮层）。
2. **框架 decor 先装**：调用 PhoneWindow 的标准安装流程生成框架 DecorView。
3. **膨胀模板**：按形态膨胀 abc_screen_toolbar 或 abc_screen_simple 等 AppCompat 屏幕模板。
4. **content 掉包**：把框架 decor 的 android.R.id.content 替换为 subDecor 的内容容器——应用 setContentView 的目标 View 树从这一步起挂在 AppCompat 的容器里。
5. **挂窗**：把 subDecor 加入框架 decor。
6. **补边**：处理状态栏与内容边距（applyFixedSizeWindow/updateStatusGuard 路径）。

两条时序边界由此而来：requestWindowFeature 必须在 setContentView 之前调用（subDecor 装好后再改窗口特征直接抛异常）；AppCompatDialog 的面板延迟装配使 setButton/setView 在 show() 后失效，但 setTitle/setMessage 直改 view 仍生效。

依据：AndroidLibs/androidx（appcompat 1.x，HEAD f38a5e5）AppCompatDelegateImpl 类头与沉淀文档 §1。

**Q2: [learning] XML 里写的 TextView，运行时为什么变成 AppCompatTextView？调包在什么时机发生、有没有漏网情况？**

调包发生在 View 膨胀期：AppCompatViewInflater.createView 对高频控件（TextView、ImageView、Button 等）用 switch 硬编码直造对应 AppCompat 壳，长尾控件走反射兜底，并预留 viewInflaterClass 扩展点整体替换——XML 标签名不变，实例类型在 inflate 返回前被替换。

装配细节与例外：

1. **switch 未命中也要自造**：即使没有 AppCompat 壳，inflate 也经由 inflater 统一出口创建，保证 android:theme 指定的子主题不丢失——直接放行会丢主题上下文。
2. **控件壳两段式**：以 AppCompatButton 为样板，构造做三件事——super 构造前用 TintContextWrapper.wrap 包壳、helper 装载兼容属性、着色交 ResourceManagerInternal；“super 先干原活、helper 补兼容”是家族共性。
3. **家族例外**：ToggleButton 不包壳；AppCompatImageView 的 setImageResource 整个劫持不调 super（要经过自己的资源解析路径）。
4. **能力搬运的意义**：壳让老平台获得 tint、矢量图、auto-size、emoji 等新版本能力；反之排查“XML 写了属性没生效”时，先确认实际实例类型是不是 AppCompat 壳——被人手动 new 出来的控件不经过调包，壳能力不存在。

依据：AndroidLibs/androidx 的 AppCompatViewInflater、AppCompatButton 与沉淀文档 §2。

**Q3: [learning] setDefaultNightMode 后界面是怎么更新的？为什么有时原地刷新、有时整 Activity 重建？**

AppCompatDelegate.setDefaultNightMode 经静态注册表广播到每个活实例，各实例走 applyApplicationSpecificConfig 生效链：能原地刷新资源就回调 onConfigurationChanged，接不住才 recreate。是否重建由“重建裁决双账本”对账决定，不是简单的开关。

机制要点：

1. **静态到实例的分发**：sActivityDelegates 是活实例的弱引用注册表，静态设置经它中转——已销毁的实例自动失效，不会泄漏。
2. **双账本裁决**：mEffectiveConfiguration 快照与合成的新配置逐项对账，并结合 manifest 的 configChanges 声明判断：应用声明接得住的变更走 onConfigurationChanged 原地刷资源，接不住的（如 uiMode 未声明）走 recreate。
3. **防循环两道闸**：allowReconfiguration=false 与 locales 冻结——夜间模式与语言设置的联动刷新不会互相触发无限重建。
4. **排查落点**：夜间切换后“有的页面重建、有的原地刷”通常不是 bug，而是各页面 manifest 声明与视图状态差异的对账结果；要统一行为先统一 configChanges 声明，再查是否持有按旧 Configuration 记忆的状态。

依据：AndroidLibs/androidx 的 AppCompatDelegateImpl（applyApplicationSpecificConfig、sActivityDelegates）与沉淀文档 §1。

**Q4: [learning] 着色（tint）是怎么统一收口的？“null”返回值代表没找到吗？**

着色走 ResourceManagerInternal（机制层）加 AppCompatDrawableManager（策略层）两级：机制层负责 drawable 的三级加载回退、着色执行与按主题分桶缓存；策略层是“哪类控件染什么色”的决策表，两者分离使策略表可整体替换。调色查询返回 null 的语义是“不归我管”（交给调用方原样使用），不是“没找到”——混淆这两者会在自定义策略里错误地兜底。

机制与策略分工：

1. **机制层三级回退**：先查缓存，未命中按主题加载原始 drawable，再按控件类型应用 tintList；缓存按主题分桶，日夜两套配置互不污染。
2. **策略层 Hooks**：AppCompatDrawableManager 声明各控件与资源对的 tintList 映射；覆盖默认策略时继承并替换，而不是散落在业务代码里逐个 setColorFilter。
3. **排查落点**：图标颜色异常时按“实际实例是否为壳 → 该控件是否在策略表 → 缓存桶是否对应当前主题”三级查，第三级专门针对夜间切换后残留日间配色的场景。

依据：AndroidLibs/androidx 的 ResourceManagerInternal、AppCompatDrawableManager 与沉淀文档 §2。

**Q5: [learning] Toolbar 与传统 ActionBar 是什么关系？menu 的展示决策在哪里发生？**

Toolbar 是 ActionBar 的布局级替身：自绘容器（导航图标、logo、标题、自定义 view 与菜单按钮全部自己 onMeasure/onLayout），setSupportActionBar 时经 ToolbarWidgetWrapper 换装成 DecorToolbar 接口；窗口 ActionBar 路径（WindowDecorActionBar）与 Toolbar 路径（ToolbarActionBar）互斥装配，一次只有一套生效。

menu 体系三层与决策点：

1. **三层架构**：模型层（MenuBuilder/MenuItemImpl）→ 呈现层（MenuPresenter/MenuView，覆盖按钮、列表、弹出窗、对话框形态）→ 回调层（宿主 delegate 的 preparePanel 先备后开）。checkable 组状态以 MenuBuilder 为唯一裁决点。
2. **showAsAction 的决议本体**：ActionMenuPresenter.flagActionItems 按可用宽度决定按钮配额，ActionMenuView.onMeasure 宽度一变即触发重新分箱——“为什么我的菜单按钮时有时无”要按容器实际宽度查，不是按 item 数量。
3. **溢出形态**：按屏幕最小边 ≥720dp 选择级联或标准弹出。
4. **共存实现**：ToolbarActionBar 用“占位 View 骗过框架 preparePanel”让两套 ActionBar 机制在同一窗口体系下共存。

依据：AndroidLibs/androidx 的 Toolbar、MenuBuilder、ActionMenuPresenter 与沉淀文档 §3、§4。

## 第二章 ViewBinding

**Q6: [learning] ViewBinding 是什么，怎样启用并生成绑定类？**

ViewBinding 是官方视图绑定库，为每个布局在编译期生成一个类型安全的绑定类，替代手动 findViewById。启用后构建时扫描 layout 文件生成绑定类，绑定类内部仍用 LayoutInflater 加载布局：

1. **启用**：在模块 build.gradle 的 android.buildFeatures 中设 `viewBinding true`。buildFeatures 是 AGP 按需启用编译期功能的配置块，开启后才生成绑定代码，避免引入不必要的代码生成。
2. **生成与命名**：每个 layout 文件生成一个绑定类，类名把文件名转 Pascal 大小写再加 Binding，例如 activity_main.xml 生成 ActivityMainBinding。生成发生在编译期扫描 layout 时，绑定类内部经传入的 LayoutInflater 加载布局并持有 rootView。
3. **忽略布局**：在某个布局的根标签加 `tools:viewBindingIgnore="true"`，可让该文件不生成绑定类。
4. **绑定类内容**：每个带 id 的视图生成一个对应字段，类型安全、无需 findViewById；getRoot() 返回该布局的根视图引用。

**Q7: [learning] ViewBinding 在 Activity 与 Fragment 中怎样使用，为什么 Fragment 要在 onDestroyView 清空 binding？**

通过绑定类的 inflate 取得实例、getRoot 取得根视图：Activity 把根视图交给 setContentView，Fragment 在 onCreateView 返回根视图，并在 onDestroyView 把 binding 置空：

1. **Activity**：`binding = ActivityMainBinding.inflate(getLayoutInflater())`，再 `setContentView(binding.getRoot())`，之后用 binding.name 等字段直接访问视图、设置监听。
2. **Fragment**：在 onCreateView 用 `binding = ActivityMainBinding.inflate(inflater, container, false)`，返回 `binding.getRoot()`。传入 container 且 attachToRoot 为 false，让布局参数按父容器正确生成但不立即挂载。
3. **清空 binding**：Fragment 实例可能比它的视图活得久（返回栈回退、换页只销毁视图），在 onDestroyView 里 `binding = null` 解除对旧视图树的引用，避免泄漏；视图重建后再重新 inflate 绑定新视图。

**Q8: [learning] 同一 id 在不同配置布局中类型不同，ViewBinding 怎样确定字段类型，tools:viewBindingType 有什么用？**

同一 id 在不同配置（如 layout 与 layout-land）下对应不同控件类型时，ViewBinding 按这些类型的公共基类生成字段；类型差异较大时可能退化为 View，丢失具体控件 API，可用 tools:viewBindingType 显式指定生成类型：

1. **公共基类规则**：ViewBinding 比较各配置下该 id 的控件类型，取公共基类作为字段类型。若两个类型只在 View 处汇合，字段就退化为 View，无法直接调用子类方法，需手动强转。
2. **显式指定**：在某一配置的控件上加 `tools:viewBindingType="TextView"`，告知编译器该字段统一按 TextView 生成，恢复类型安全的 API 访问。
3. **边界**：具体退化结果与生成行为随 AGP 版本变化，以实际生成的绑定类为准。需要访问子类 API 时优先用 tools:viewBindingType 对齐类型，而非依赖运行时强转。
