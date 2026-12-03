# ViewBinding

> androidx.viewbinding 视图绑定库学习资料。边界：本文回答 ViewBinding 的启用与绑定类生成、Activity/Fragment 用法、不同配置布局的字段类型处理；LayoutInflater 与 inflate 机制归 [02-View绘制.md](../05-界面与窗口/01-View绘制.md)，AppCompat 控件调包归 [04-AppCompat装配.md](04-AppCompat装配.md)。生成行为以所用 AGP 版本为准。Q 序列即结构，供 atlas 同源直读。

**Q1: [learning] ViewBinding 是什么，怎样启用并生成绑定类？**

ViewBinding 是官方视图绑定库，为每个布局在编译期生成一个类型安全的绑定类，替代手动 findViewById。启用后构建时扫描 layout 文件生成绑定类，绑定类内部仍用 LayoutInflater 加载布局：

1. **启用**：在模块 build.gradle 的 android.buildFeatures 中设 `viewBinding true`。buildFeatures 是 AGP 按需启用编译期功能的配置块，开启后才生成绑定代码，避免引入不必要的代码生成。
2. **生成与命名**：每个 layout 文件生成一个绑定类，类名把文件名转 Pascal 大小写再加 Binding，例如 activity_main.xml 生成 ActivityMainBinding。生成发生在编译期扫描 layout 时，绑定类内部经传入的 LayoutInflater 加载布局并持有 rootView。
3. **忽略布局**：在某个布局的根标签加 `tools:viewBindingIgnore="true"`，可让该文件不生成绑定类。
4. **绑定类内容**：每个带 id 的视图生成一个对应字段，类型安全、无需 findViewById；getRoot() 返回该布局的根视图引用。

**Q2: [learning] ViewBinding 在 Activity 与 Fragment 中怎样使用，为什么 Fragment 要在 onDestroyView 清空 binding？**

通过绑定类的 inflate 取得实例、getRoot 取得根视图：Activity 把根视图交给 setContentView，Fragment 在 onCreateView 返回根视图，并在 onDestroyView 把 binding 置空：

1. **Activity**：`binding = ActivityMainBinding.inflate(getLayoutInflater())`，再 `setContentView(binding.getRoot())`，之后用 binding.name 等字段直接访问视图、设置监听。
2. **Fragment**：在 onCreateView 用 `binding = ActivityMainBinding.inflate(inflater, container, false)`，返回 `binding.getRoot()`。传入 container 且 attachToRoot 为 false，让布局参数按父容器正确生成但不立即挂载。
3. **清空 binding**：Fragment 实例可能比它的视图活得久（返回栈回退、换页只销毁视图），在 onDestroyView 里 `binding = null` 解除对旧视图树的引用，避免泄漏；视图重建后再重新 inflate 绑定新视图。

**Q3: [learning] 同一 id 在不同配置布局中类型不同，ViewBinding 怎样确定字段类型，tools:viewBindingType 有什么用？**

同一 id 在不同配置（如 layout 与 layout-land）下对应不同控件类型时，ViewBinding 按这些类型的公共基类生成字段；类型差异较大时可能退化为 View，丢失具体控件 API，可用 tools:viewBindingType 显式指定生成类型：

1. **公共基类规则**：ViewBinding 比较各配置下该 id 的控件类型，取公共基类作为字段类型。若两个类型只在 View 处汇合，字段就退化为 View，无法直接调用子类方法，需手动强转。
2. **显式指定**：在某一配置的控件上加 `tools:viewBindingType="TextView"`，告知编译器该字段统一按 TextView 生成，恢复类型安全的 API 访问。
3. **边界**：具体退化结果与生成行为随 AGP 版本变化，以实际生成的绑定类为准。需要访问子类 API 时优先用 tools:viewBindingType 对齐类型，而非依赖运行时强转。