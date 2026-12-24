# 17 init.rc 怎么变成服务表

> 回答：Mini 解析器怎么把文本变成 `Service` 结构；缩进为什么不起作用；`oneshot` 怎么知道属于谁；真 init 的解析器比它多做哪些事。
> 对照：学习记录 04 §1-2（读取回显、解析 service 段）。
> 止步线：讲到「行导向状态机」为止。真 init 的 action/import 解析器内部（22 篇再讲）。

## 一句话结论

Mini 解析器是逐行状态机：`ifstream` 按行读，`istringstream >>` 切词（自动吞掉缩进），`service` 行开新条目，`oneshot`/`socket` 行靠「修改最后一条」挂到当前服务上。`services.back()` 这个隐式「当前服务」指针就是状态机的全部状态。真 init 用同样的行导向骨架，只是把「修改最后一条」换成了带类型检查的 Parser 体系。

## 类比

像你在 App 里解析一行行 CSV：读到 `service` 相当于 `list.add(new Item())`，读到缩进的选项相当于 `list.get(list.size()-1).setXxx()`。缩进只是给人看的，解析器眼里只有行首的第一个词。

## 机制分步

1. `ifstream` 逐行读；`getline` 处理换行。
2. `istringstream >> keyword` 自动跳过行首空白；提取失败（空行）直接下一行。
3. 行首 `#` 开头 → 注释行，跳过。
4. `service` 行 → 新建 `Service`，名字与路径必填，剩余 token 进 `args`。
5. `oneshot` → 置 `services.back().oneshot = true`。
6. `socket` → 校验字段数与八进制权限，挂进 `services.back().sockets`。
7. 其他词 → `Unknown rc line` 警告，继续。

## 源码作证

Mini 解析器的主循环与 service 分支——注意 33 行的失败检查（你 04 记录里补上的那处）：

```cpp
    while (std::getline(rc, line)) {
        std::istringstream tokens(line);
        std::string keyword;
        if(!(tokens >> keyword)) {
            continue;
        }

        if(keyword[0] == '#') {
            continue;
        }

        if (keyword == "service") {
            Service svc;
            if (!(tokens >> svc.name >> svc.path)) {
                std::cerr << "Bad service line: " << line << std::endl;
                continue;
            }
            svc.oneshot = false;
            svc.pid = -1;
            std::string arg;
            while (tokens >> arg) {
                svc.args.push_back(arg);
            }
            services.push_back(svc);
```

`M:src/init_rc.cpp`:20-43。

oneshot 与 socket 分支。`services.back()` 就是「当前服务」；socket 行的三处校验（无服务上下文、多余字段、权限范围）都是你 05 阶段写的：

```cpp
        } else if (keyword == "oneshot") {
            if (!services.empty()) {
                services.back().oneshot = true;
            }
        
        } else if (keyword == "socket") {
            if (services.empty()) {
                std::cerr << "Socket line without service: " << line << std::endl;
                continue;
            }

            SocketDescriptor socket;
            std::string perm_str;
            std::string extra;
            
            if (!(tokens >> socket.name >> socket.type >> perm_str) || (tokens >> extra)) {
                std::cerr << "Bad socket line: " << line << std::endl;
                continue;
            }
                errno = 0;

            char* end = nullptr;
            long perm = std::strtol(perm_str.c_str(), &end, 8);

            if (errno != 0 || end == perm_str.c_str() ||
                *end != '\0' || perm < 0 || perm > 0777) {
                std::cerr << "Bad socket permission: "
                        << perm_str << std::endl;
                continue;
            }

            socket.perm = static_cast<mode_t>(perm);
            services.back().sockets.push_back(socket);
        } else {
            std::cerr << "Unknown rc line: " <<line << std::endl;
        }
```

`M:src/init_rc.cpp`:44-79。

真 init 的同构骨架。`ParseConfigFile` 读文件 → `ParseData` 逐块分派；`ParseConfig` 自动区分文件与目录：

```cpp
bool Parser::ParseConfigFile(const std::string& path) {
    LOG(INFO) << "Parsing file " << path << "...";
    android::base::Timer t;
    auto config_contents = ReadFile(path);
    if (!config_contents.ok()) {
        LOG(INFO) << "Unable to read config file '" << path << "': " << config_contents.error();
        return false;
    }

    ParseData(path, &config_contents.value());

    LOG(VERBOSE) << "(Parsing " << path << " took " << t << ".)";
...
bool Parser::ParseConfig(const std::string& path) {
    if (is_dir(path.c_str())) {
        return ParseConfigDir(path);
    }
    return ParseConfigFile(path);
}
```

`A:system/core/init/parser.cpp`:144-155,238-243。

service 段的解析器。`ParseSection` 校验「必须同时有名字和程序」，比 Mini 的 `!(tokens >> name >> path)` 严格一档：

```cpp
Result<void> ServiceParser::ParseSection(std::vector<std::string>&& args,
                                         const std::string& filename, int line) {
    if (args.size() < 3) {
        return Error() << "services must have a name and a program";
    }

    const std::string& name = args[1];
    if (!IsValidName(name)) {
        return Error() << "invalid service name '" << name << "'";
    }
```

`A:system/core/init/service_parser.cpp`:622-631。

## 对照你做过的实验

把 Mini 解析器编成独立测试台（源文件原样复制，只加一个打印 main），喂五种输入：

```bash
cd /tmp/article_exp/exp17
g++ -std=c++17 -O2 main17.cpp init_rc.cpp -o harness
./harness good.rc
```

```text
2 service(s) parsed:
  [0] logserv path=/system/bin/logserv oneshot=true socket=logdw/dgram/0666
  [1] quickdie path=/system/bin/logserv oneshot=false
```

四种坏输入的结果表：

| 输入 | 结果 | 根因 |
| --- | --- | --- |
| `service broken /bin/noargs-extra 1 2` | 收下，多出的 token 进 args | service 行「名字+路径」之后全是程序参数，是设计而非错误 |
| `oneshot` 在 service 之前 | **无任何警告，静默丢弃** | oneshot 分支只判 `!empty()`，没有 else 报错路径 |
| `socket lonely dgram 0666` | `Socket line without service` | socket 分支的显式检查 |
| `trigger boot` + 缩进的 `start foo` | `Unknown rc line` ×2 | 落入 else；缩进不影响判定 |

第二行是本篇最有价值的发现：**静默吞掉**。你 04 记录里给 service 行补过失败检查，但 oneshot 的「无服务上下文」路径一直没有报错——孤儿选项不报错也不生效，比报错更危险。真 init 对此的处理是结构性的：`oneshot` 不属于任何段落时，`ParseLineSection` 根本找不到当前 service 对象，直接返回错误。

## 反过来会怎样

- 缩进写错（顶格写 `oneshot`）：Mini 完全不受影响——`>>` 跳过空白，缩进只是给人看的排版。真 init 同样。
- 两个 service 之间夹一行 `socket`：落到前一个服务的 sockets 里——「当前服务」语义的副作用，检查手段是数一数解析结果。
- 多余 token 当参数（bad1 的 `1 2`）：logserv 收到 `argv[1]=1`——命令行参数拼错了要等运行期才暴露，解析期不拦。

## 自测

1. 解析器的「状态」存在哪个变量里？三种分支分别怎么用它？
2. 为什么缩进不起作用？哪一步吞掉了它？
3. 四种坏输入里哪一种不报警告？为什么比报警告更危险？
4. 真 init 的 `ParseSection` 比 Mini 的 service 分支多校验了什么？

## 延伸

真 init 的 action/import 解析与属性触发见 22 篇；《Android分区与镜像》第 6 章 6.5 节有 rc 加载顺序。
