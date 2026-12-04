# 05 为什么 /init 必须静态链接

> 回答：`-static` 到底省掉了什么；内核执行程序时要不要动态链接器；动态程序进了 initramfs 会怎么样。
> 对照：学习记录 01 §2（静态编译、动态编译）、02 §1（首阶段 ELF 全部 `-static`）。
> 止步线：讲到 ELF 装载与入口切换为止。重定位表、PLT/GOT 的细节不讲。

## 一句话结论

内核不负责「补齐依赖」，它只按 ELF 头装东西。静态可执行文件自给自足，内核装完直接跳入口；动态可执行文件的 ELF 里有一段 `PT_INTERP`，写着解释器路径——内核会先把这个解释器也装进来，并让入口指向它。initramfs 里没有解释器，动态程序一执行就 ENOENT。

## 类比

静态链接像打包好的 APK（资源全带，装了就能跑）；动态链接像依赖 Play 服务的 app——装是装上了，运行时得去系统里找那个服务。initramfs 是一台「没装 Play 服务的新手机」，动态 app 第一行就崩。

## 机制分步

1. `execve` 交给 ELF 处理器 `load_elf_binary`。
2. 校验魔数 `\x7fELF`、文件类型、目标架构。
3. 遍历程序头表：`PT_LOAD` 段逐个映射进地址空间。
4. 见到 `PT_INTERP` → 把里面的路径当文件打开，装入解释器。
5. 入口地址二选一：有解释器用解释器的入口，没有用 `e_entry`。
6. 搭新栈、换地址空间、跳入口。

## 源码作证

入口校验三连：魔数、类型、架构。任何一项不过，`-ENOEXEC` 退出——这就是 13 篇里 ENOEXEC 的源头：

```c

static int load_elf_binary(struct linux_binprm *bprm)
{
	struct file *interpreter = NULL; /* to shut gcc up */
	unsigned long load_addr, load_bias = 0, phdr_addr = 0;
	int load_addr_set = 0;
	unsigned long error;
	struct elf_phdr *elf_ppnt, *elf_phdata, *interp_elf_phdata = NULL;
	struct elf_phdr *elf_property_phdata = NULL;
	unsigned long elf_bss, elf_brk;
	int bss_prot = 0;
	int retval, i;
	unsigned long elf_entry;
	unsigned long e_entry;
	unsigned long interp_load_addr = 0;
	unsigned long start_code, end_code, start_data, end_data;
	unsigned long reloc_func_desc __maybe_unused = 0;
	int executable_stack = EXSTACK_DEFAULT;
	struct elfhdr *elf_ex = (struct elfhdr *)bprm->buf;
	struct elfhdr *interp_elf_ex = NULL;
	struct arch_elf_state arch_state = INIT_ARCH_ELF_STATE;
	struct mm_struct *mm;
	struct pt_regs *regs;

	retval = -ENOEXEC;
	/* First of all, some simple consistency checks */
	if (memcmp(elf_ex->e_ident, ELFMAG, SELFMAG) != 0)
		goto out;

	if (elf_ex->e_type != ET_EXEC && elf_ex->e_type != ET_DYN)
		goto out;
	if (!elf_check_arch(elf_ex))
		goto out;
```

`K:fs/binfmt_elf.c`:822-854。

入口二选一。`interpreter` 非空说明这是动态程序，入口取解释器的 `e_entry`；静态程序直接用自身的 `e_entry`：

```c

	if (interpreter) {
		elf_entry = load_elf_interp(interp_elf_ex,
					    interpreter,
					    load_bias, interp_elf_phdata,
					    &arch_state);
		if (!IS_ERR((void *)elf_entry)) {
			/*
			 * load_elf_interp() returns relocation
			 * adjustment
			 */
			interp_load_addr = elf_entry;
			elf_entry += interp_elf_ex->e_entry;
		}
		if (BAD_ADDR(elf_entry)) {
			retval = IS_ERR((void *)elf_entry) ?
					(int)elf_entry : -EINVAL;
			goto out_free_dentry;
		}
		reloc_func_desc = interp_load_addr;

		allow_write_access(interpreter);
		fput(interpreter);

		kfree(interp_elf_ex);
		kfree(interp_elf_phdata);
	} else {
		elf_entry = e_entry;
		if (BAD_ADDR(elf_entry)) {
			retval = -EINVAL;
			goto out_free_dentry;
		}
	}
```

`K:fs/binfmt_elf.c`:1225-1257。

## 对照你做过的实验

实验一：同一个 hello.cpp 两种编法，程序头对比。

```bash
cd /tmp/article_exp
g++ -std=c++17 -O2 -static exp03/hello.cpp -o hello_static
g++ -std=c++17 -O2 exp03/hello.cpp -o hello_dynamic
file hello_static | sed 's/.*: //'
file hello_dynamic | sed 's/.*: //'
readelf -l hello_dynamic | grep -A1 INTERP | head -3
readelf -l hello_static | grep -c INTERP
```

```text
hello_static: ELF 64-bit LSB executable, x86-64, version 1 (GNU/Linux), statically linked, not stripped
hello_dynamic: ELF 64-bit LSB pie executable, x86-64, version 1 (SYSV), dynamically linked, interpreter /lib64/ld-linux-x86-64.so.2, not stripped
  INTERP         0x0000000000000318      0x0000000000000318      0x0000000000000318
                 0x000000000000001c      0x000000000000001c      R      0x1
0
```

动态版有 `INTERP` 段（28 字节，内容就是 `/lib64/ld-linux-x86-64.so.2`）；静态版一条 `INTERP` 都没有。`file` 命令读的正是这一段。

实验二：把动态版塞进 initramfs 当 `/init` 启动：

```bash
cd /home/liang/Project/MyProject/Mini_Android
timeout 50 qemu-system-x86_64 -m 1024 \
  -kernel /home/liang/Project/AAOS13_kernel/common/arch/x86/boot/bzImage \
  -initrd /tmp/article_exp/exp05/initramfs_dynamic.gz \
  -append "console=ttyS0,115200n8 8250.nr_uarts=1 rdinit=/init loglevel=7" \
  -display none -serial stdio -monitor none -no-reboot
```

```text
[    0.872235] Run /init as init process
[    0.876953] Failed to execute /init (error -2)
[    0.877867] Kernel panic - not syncing: No working init found.  Try passing init= option to kernel.
```

`error -2` 是 ENOENT：注意这里不是「文件不存在」——`/init` 明明在（`init_eaccess` 通过了，所以走了执行而不是转磁盘根），是 ELF 处理器去打开 `PT_INTERP` 里写的解释器时找不到文件。随后兜底链开工、全部失败、panic——把 02 篇的失败链完整走了一遍。

实验三（对照）：静态版当 `/init`，一切正常（03 篇实验三的 `hello from tiny init, pid = 1`）。

## 对照 Mini

Mini 的两个 init 都 `-static`（学习记录 01 §2 的对比结论）。代价看得见：`build/init-static` 2.4 MB，大部分是整个 glibc。好处也看得见：initramfs 856 KB 装得下，且不依赖任何运行时环境。真 init 用动态链接 + ramdisk 里带全套 `.so`，那是为了 SELinux/属性系统等对 glibc 运行时配置的依赖——代价是 ramdisk 里必须带齐解释器与库，AAOS 的 ramdisk 里就有 `/lib64/ld-*` 与 `libc.so`。

## 反过来会怎样

- 归档里补齐 `/lib64/ld-linux-x86-64.so.2` 与 `libc.so.6` 后动态版也能当 init——但路径必须与 `PT_INTERP` 完全一致，少一个符号链接都不行。
- `kernel_execve` 失败返回 `-2` 后，内核不会重试或改参数，直接走兜底链——「程序在但不完整」和「程序不存在」在内核眼里是两种可区分的错误，报错文案也不同（「Failed to execute」对比静默跳过）。

## 读这段代码需要的 C++

`file` 输出里的 `interpreter /lib64/ld-linux-x86-64.so.2` 与 `readelf -l` 的 `INTERP` 段是同一件事：ELF 文件里一段固定格式的表项（程序头，Program Header），每项 56 字节，`p_type` 字段区分用途。`PT_LOAD` 是「装进内存的段」，`PT_INTERP` 是「先装这个路径的文件」。C++ 程序员视角：它像资源清单，内核是按清单逐项装载的加载器。

## 自测

1. 动态程序执行时报 `error -2`，是哪个文件 ENOENT？怎么验证你的答案？
2. 静态 ELF 为什么没有 `INTERP` 段？加上 `-static` 后 glibc 的代码去了哪里？
3. 内核对 ELF 的三类校验是什么？分别挡住什么错误文件？
4. 有解释器时入口地址来自谁？没有时呢？

## 延伸

execve 的完整换血过程（地址空间、栈、信号）在 13 篇展开；《Android分区与镜像》[第 18 章 18.1.7 节](../Android分区与镜像/06-实践与附录/01-端到端验证手册.md)的 `unpack_bootimg` 可以直接看真机 ramdisk 里带了哪些库。
