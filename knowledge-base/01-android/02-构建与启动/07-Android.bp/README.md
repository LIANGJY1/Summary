# 第 7 篇　Android.bp 语法与实战

5 章、99 题。[构建全貌](01-基础概念与语法.md#q1) · [按属性查找](#按属性查找) · [逐题目录](#逐题目录) · [本卷目录](../README.md)

## 学习路线

本篇以 Android 13 为准。读一份构建文件时，先认出模块和产物，再沿依赖找到输入，最后核对安装结果。

1. [基础概念与语法](01-基础概念与语法.md)（12 题）　从构建全貌到文件结构，读懂一份模块声明。
2. [模块体系](02-模块体系.md)（18 题）　按产物选择模块类型，区分通用属性和专用属性。
3. [依赖与配置机制](03-依赖与配置机制.md)（27 题）　从依赖关系出发，确定可见范围、复用规则和目标变体。
4. [构建与安装机制](04-构建与安装机制.md)（26 题）　从源码生成和预编译件接入，追到应用打包、产品选装与发布。
5. [综合实践](05-综合实践.md)（16 题）　通过库、系统服务和应用三个案例验证构建结果，定位常见故障。

## 按属性查找

- 声明与输入 → [`name`、`stem`](02-模块体系.md#q3) · [`srcs`、`exclude_srcs`](01-基础概念与语法.md#q11) · [`:module`、`:module{.tag}`](01-基础概念与语法.md#q12) · [`+=`](01-基础概念与语法.md#q9) · [`bpfmt`](01-基础概念与语法.md#q7)
- 模块类型 → [`cc_binary`、`cc_library`、`cc_library_headers`](02-模块体系.md#q5) · [`cc_library`](02-模块体系.md#q17) · [`cc_binary`](02-模块体系.md#q6) · [`cc_library_static`](02-模块体系.md#q7) · [`java_library`、`java_sdk_library`、`android_library`、`android_app`](02-模块体系.md#q11) · [`cc_test`、`android_test`](02-模块体系.md#q16)
- 编译参数 → [`cflags`、`cppflags`、`conlyflags`、`ldflags`](02-模块体系.md#q8) · [`stl`、`system_shared_libs`](02-模块体系.md#q9) · [`strip`](02-模块体系.md#q10)
- 头文件 → [`-I` 与 `#include`](03-依赖与配置机制.md#q4) · [`local_include_dirs`、`include_dirs`、`export_include_dirs`](03-依赖与配置机制.md#q3) · [`header_libs`、`export_header_lib_headers` 与 `export_include_dirs` 对照](03-依赖与配置机制.md#q5)
- 原生链接 → [`static_libs`、`shared_libs`](03-依赖与配置机制.md#q6) · [`whole_static_libs`](03-依赖与配置机制.md#q7) · [`runtime_libs`](03-依赖与配置机制.md#q8) · [`stubs`、`ndk_library`](04-构建与安装机制.md#q24) · [`double_loadable`](04-构建与安装机制.md#q25)
- 脚本与扩展 → [`sh_binary`、`python_binary_host`](02-模块体系.md#q14) · [`rustlibs`](02-模块体系.md#q15) · [`bootstrap_go_package`](04-构建与安装机制.md#q9)
- 应用依赖 → [`libs`、`static_libs`](03-依赖与配置机制.md#q9) · [`jni_libs`、`use_embedded_native_libs`](03-依赖与配置机制.md#q10) · [`sdk_version`、`platform_apis`、`min_sdk_version`](02-模块体系.md#q12) · [`manifest`、`resource_dirs`、`asset_dirs`](02-模块体系.md#q13)
- 复用与访问 → [`filegroup`](03-依赖与配置机制.md#q12) · [`cc_defaults`](03-依赖与配置机制.md#q13) · [`defaults` 合并](03-依赖与配置机制.md#q14) · [`soong_namespace`、`imports`](03-依赖与配置机制.md#q15) · [`visibility`](03-依赖与配置机制.md#q16) · [`defaults_visibility`](03-依赖与配置机制.md#q17) · [`package`](03-依赖与配置机制.md#q18) · [`licenses`](03-依赖与配置机制.md#q19)
- 目标与条件 → [`arch`](03-依赖与配置机制.md#q21) · [`arch`、`multilib`、`compile_multilib`](03-依赖与配置机制.md#q22) · [`target`](03-依赖与配置机制.md#q23) · [`vendor_available`、`host_supported`](03-依赖与配置机制.md#q24) · [`enabled`、`exclude_*`](03-依赖与配置机制.md#q25) · [`product_variables`](03-依赖与配置机制.md#q26) · [`soong_config_variables`](03-依赖与配置机制.md#q27)
- 生成文件 → [`genrule`](04-构建与安装机制.md#q2) · [`genrule`、`gensrcs`](04-构建与安装机制.md#q3) · [`cmd`、`$(location)`、`$(in)`、`$(out)`](04-构建与安装机制.md#q4) · [`generated_sources`、`generated_headers`、`export_generated_headers`](04-构建与安装机制.md#q5) · [`proto`](04-构建与安装机制.md#q6) · [`sysprop_library`](04-构建与安装机制.md#q7) · [`aidl_interface`](04-构建与安装机制.md#q8)
- 预编译件 → [`cc_prebuilt_library_shared`](04-构建与安装机制.md#q10) · [`java_import`、`android_library_import`、`android_app_import`](04-构建与安装机制.md#q11) · [`prebuilt_etc`](04-构建与安装机制.md#q21)
- 应用交付 → [`overrides`、`override_android_app`](04-构建与安装机制.md#q13) · [`runtime_resource_overlay`](04-构建与安装机制.md#q14) · [`optimize`、`dex_preopt`](04-构建与安装机制.md#q15) · [`certificate`、`privileged`](04-构建与安装机制.md#q16)
- 选装与发布 → [`PRODUCT_PACKAGES`](04-构建与安装机制.md#q17) · [`phony`、`required`](04-构建与安装机制.md#q18) · [`vendor`、`product_specific`、`device_specific`](04-构建与安装机制.md#q19) · [`relative_install_path`](04-构建与安装机制.md#q20) · [`init_rc`、`vintf_fragments`](04-构建与安装机制.md#q22) · [`apex_available`](04-构建与安装机制.md#q23) · [`dist`、`dists`](04-构建与安装机制.md#q26)

## 逐题目录

### [第 41 章　基础概念与语法](01-基础概念与语法.md)

#### 41.1　构建体系

- [Q1　什么是 Android.bp？它如何组织系统构建？](01-基础概念与语法.md#q1)
- [Q2　拿到一个 Android.bp，如何快速阅读？](01-基础概念与语法.md#q2)
- [Q3　Android.bp、Soong 和 Ninja 如何分工？](01-基础概念与语法.md#q3)
- [Q4　模块、属性和依赖是什么关系？](01-基础概念与语法.md#q4)

#### 41.2　文件结构

- [Q5　Android.bp 文件由哪些声明组成？](01-基础概念与语法.md#q5)
- [Q6　目录如何划分构建包？（package、build）](01-基础概念与语法.md#q6)
- [Q7　模块声明如何书写和格式化？（bpfmt）](01-基础概念与语法.md#q7)

#### 41.3　数据类型与表达式

- [Q8　属性值有哪些数据类型？](01-基础概念与语法.md#q8)
- [Q9　变量如何定义和追加？（=、+=）](01-基础概念与语法.md#q9)
- [Q10　不同类型的值如何合并？（+）](01-基础概念与语法.md#q10)

#### 41.4　文件与模块引用

- [Q11　如何选择和排除源文件？（srcs、exclude_srcs）](01-基础概念与语法.md#q11)
- [Q12　如何引用模块输出？（:module、:module{.tag}）](01-基础概念与语法.md#q12)

### [第 42 章　模块体系](02-模块体系.md)

#### 42.1　模块分类与通用属性

- [Q1　模块按用途分为哪几类？](02-模块体系.md#q1)
- [Q2　模块有哪些常用属性？（name、srcs、defaults）](02-模块体系.md#q2)
- [Q3　模块名和产物名有什么区别？（name、stem）](02-模块体系.md#q3)
- [Q4　主机工具与设备程序如何区分？（host_supported）](02-模块体系.md#q4)

#### 42.2　原生程序与库

- [Q5　如何选择原生模块？（cc_binary、cc_library）](02-模块体系.md#q5)
- [Q6　cc_binary 是什么？](02-模块体系.md#q6)
- [Q7　cc_library_static 是什么？](02-模块体系.md#q7)
- [Q8　编译和链接参数如何分工？（cflags、ldflags）](02-模块体系.md#q8)
- [Q9　如何选择默认链接库？（stl、system_shared_libs）](02-模块体系.md#q9)
- [Q10　如何控制符号剥离？（strip）](02-模块体系.md#q10)

#### 42.3　Java 库与 Android 应用

- [Q11　如何选择 Java 库、资源库和应用？（java_library、android_library、android_app）](02-模块体系.md#q11)
- [Q12　编译接口和最低版本如何设置？（sdk_version、min_sdk_version）](02-模块体系.md#q12)
- [Q13　应用如何组织清单与资源？（manifest、resource_dirs、asset_dirs）](02-模块体系.md#q13)

#### 42.4　其他语言与测试

- [Q14　如何声明脚本和主机工具？（sh_binary、python_binary_host）](02-模块体系.md#q14)
- [Q15　如何组织 Rust 模块？（rust_binary、rust_library、rustlibs）](02-模块体系.md#q15)
- [Q16　如何选择测试模块？（cc_test、java_test、android_test）](02-模块体系.md#q16)

#### 42.5　原生库模块

- [Q17　cc_library 是什么？](02-模块体系.md#q17)

- [Q18　defaults、init_rc 和 srcs 分别做什么？](02-模块体系.md#q18)

### [第 43 章　依赖与配置机制](03-依赖与配置机制.md)

#### 43.1　依赖模型

- [Q1　模块依赖按作用分为哪几类？](03-依赖与配置机制.md#q1)
- [Q2　直接依赖如何影响下游模块？](03-依赖与配置机制.md#q2)

#### 43.2　原生头文件与链接

- [Q3　如何设置头文件搜索路径？（local_include_dirs、export_include_dirs）](03-依赖与配置机制.md#q3)
- [Q4　-I 目录和 #include 相对路径如何配合查找头文件？](03-依赖与配置机制.md#q4)
- [Q5　header_libs、export_header_lib_headers 和 export_include_dirs 分别做什么？](03-依赖与配置机制.md#q5)
- [Q6　静态链接和动态链接有什么区别？（static_libs、shared_libs）](03-依赖与配置机制.md#q6)
- [Q7　何时需要整体链接静态库？（whole_static_libs）](03-依赖与配置机制.md#q7)
- [Q8　如何声明运行时依赖？（runtime_libs）](03-依赖与配置机制.md#q8)

#### 43.3　Java 依赖与原生库

- [Q9　Java 依赖如何参与合包？（libs、static_libs）](03-依赖与配置机制.md#q9)
- [Q10　应用如何引入原生库？（jni_libs）](03-依赖与配置机制.md#q10)

#### 43.4　配置复用

- [Q11　如何选择变量、文件组和属性模板？](03-依赖与配置机制.md#q11)
- [Q12　如何共享一组文件？（filegroup）](03-依赖与配置机制.md#q12)
- [Q13　cc_defaults 是什么？](03-依赖与配置机制.md#q13)
- [Q14　模板属性如何合并？（defaults、cc_defaults）](03-依赖与配置机制.md#q14)

#### 43.5　名称解析与访问控制

- [Q15　跨命名空间如何查找模块？（soong_namespace、imports）](03-依赖与配置机制.md#q15)
- [Q16　如何限制跨包依赖？（visibility）](03-依赖与配置机制.md#q16)
- [Q17　如何限制模板的使用范围？（defaults_visibility）](03-依赖与配置机制.md#q17)
- [Q18　如何设置包级默认规则？（package）](03-依赖与配置机制.md#q18)
- [Q19　如何声明模块许可？（licenses、license_kind）](03-依赖与配置机制.md#q19)

#### 43.6　模块变体与目标选择

- [Q20　什么是模块变体，依赖方如何选择变体？](03-依赖与配置机制.md#q20)
- [Q21　arch 是什么？](03-依赖与配置机制.md#q21)
- [Q22　架构与位宽如何配置？（arch、multilib、compile_multilib）](03-依赖与配置机制.md#q22)
- [Q23　如何按运行环境配置属性？（target）](03-依赖与配置机制.md#q23)
- [Q24　如何增加模块变体？（vendor_available、host_supported）](03-依赖与配置机制.md#q24)

#### 43.7　条件配置与产品开关

- [Q25　如何禁用变体或排除依赖？（enabled、exclude_*）](03-依赖与配置机制.md#q25)
- [Q26　如何使用内置产品条件？（product_variables）](03-依赖与配置机制.md#q26)
- [Q27　如何定义产品开关？（soong_config_variables）](03-依赖与配置机制.md#q27)

### [第 44 章　构建与安装机制](04-构建与安装机制.md)

#### 44.1　构建输入与代码生成

- [Q1　源码、生成文件和预编译件如何进入构建？](04-构建与安装机制.md#q1)
- [Q2　genrule 是什么？](04-构建与安装机制.md#q2)
- [Q3　如何选择生成规则？（genrule、gensrcs）](04-构建与安装机制.md#q3)
- [Q4　生成命令如何引用工具和文件？（cmd、$(location)）](04-构建与安装机制.md#q4)
- [Q5　如何使用生成的源码和头文件？（generated_sources、generated_headers）](04-构建与安装机制.md#q5)
- [Q6　如何从消息定义生成原生库？（proto）](04-构建与安装机制.md#q6)
- [Q7　如何生成系统属性接口？（sysprop_library）](04-构建与安装机制.md#q7)
- [Q8　如何生成版本化接口库？（aidl_interface）](04-构建与安装机制.md#q8)
- [Q9　如何扩展 Soong 构建能力？（bootstrap_go_package）](04-构建与安装机制.md#q9)

#### 44.2　预编译模块

- [Q10　如何接入预编译原生库？（cc_prebuilt_library_shared）](04-构建与安装机制.md#q10)
- [Q11　如何导入 JAR、AAR 和 APK？（*_import）](04-构建与安装机制.md#q11)

#### 44.3　应用打包与定制

- [Q12　系统应用有哪些定制方式？](04-构建与安装机制.md#q12)
- [Q13　应用替换和派生有什么区别？（overrides、override_android_app）](04-构建与安装机制.md#q13)
- [Q14　如何构建资源覆盖包？（runtime_resource_overlay）](04-构建与安装机制.md#q14)
- [Q15　代码优化和预编译如何分工？（optimize、dex_preopt）](04-构建与安装机制.md#q15)
- [Q16　应用签名和特权安装有什么区别？（certificate、privileged）](04-构建与安装机制.md#q16)

#### 44.4　产品选装与分区

- [Q17　模块从构建到入镜需要哪些条件？（PRODUCT_PACKAGES）](04-构建与安装机制.md#q17)
- [Q18　如何组织随装依赖？（phony、required）](04-构建与安装机制.md#q18)
- [Q19　模块如何选择安装分区？（vendor、product_specific、device_specific）](04-构建与安装机制.md#q19)
- [Q20　如何指定安装路径和文件名？（relative_install_path、stem）](04-构建与安装机制.md#q20)
- [Q21　如何安装配置文件？（prebuilt_etc）](04-构建与安装机制.md#q21)
- [Q22　服务如何随装启动脚本和接口清单？（init_rc、vintf_fragments）](04-构建与安装机制.md#q22)

#### 44.5　跨分区接口与发布

- [Q23　APEX 如何选择可打包的模块？（apex_available）](04-构建与安装机制.md#q23)
- [Q24　如何限定原生接口的可用符号？（stubs、ndk_library）](04-构建与安装机制.md#q24)
- [Q25　什么是共享库双加载？（double_loadable）](04-构建与安装机制.md#q25)
- [Q26　如何导出发布产物？（dist、dists）](04-构建与安装机制.md#q26)

### [第 45 章　综合实践](05-综合实践.md)

#### 45.1　原生库构建

- [Q1　如何建立最小可执行模块？（cc_binary）](05-综合实践.md#q1)
- [Q2　如何将公共实现拆成独立库？（cc_library）](05-综合实践.md#q2)
- [Q3　如何向跨目录调用方提供库接口？](05-综合实践.md#q3)

#### 45.2　系统服务构建

- [Q4　如何从服务入口还原直接依赖？](05-综合实践.md#q4)
- [Q5　如何追踪静态库的源码与实现？](05-综合实践.md#q5)
- [Q6　如何追踪公开头文件的间接依赖？](05-综合实践.md#q6)
- [Q7　如何查找模板引入的链接库？](05-综合实践.md#q7)
- [Q8　如何核对服务路径、启动脚本与接口清单？](05-综合实践.md#q8)
- [Q9　如何验证系统服务已启动并注册？](05-综合实践.md#q9)

#### 45.3　系统应用构建

- [Q10　如何从源码构建并预装系统应用？](05-综合实践.md#q10)
- [Q11　如何选择资源覆盖或应用替换方案？](05-综合实践.md#q11)

#### 45.4　构建问题定位

- [Q12　如何核实实际编译输入和参数？](05-综合实践.md#q12)
- [Q13　如何定位链接阶段的未定义符号？（undefined symbol）](05-综合实践.md#q13)
- [Q14　如何定位依赖变体不匹配？（missing variant）](05-综合实践.md#q14)
- [Q15　如何区分包可见性、变体和容器限制？](05-综合实践.md#q15)
- [Q16　模块编译成功却未入镜，如何排查？](05-综合实践.md#q16)
