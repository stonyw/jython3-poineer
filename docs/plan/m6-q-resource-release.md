# M6-q 资源释放：没有引用计数的 JVM 上怎么关

> 本轮起于 2026-12-02。目标不是复刻 `sys.getrefcount`，而是回答一个更窄、影响面更大的问题：
> 哪些清理依赖 CPython「最后一个引用消失就立刻执行」的语义，本运行时现在各自是什么行为，
> 以及在不做完整引用计数的前提下，哪些资源可以可靠地关掉。

## 0. 结论

- JVM 上没有「计数归零」这个时刻；唯一可观察的时机是 GC 让对象变成 **phantom reachable**。
  因此对**资源**（fd、socket channel、`RandomAccessFile`）可以用「phantom guard + 显式取消」
  在 GC 时兑现，这与 Jython2 用 `ReferenceQueue` 收弱引用、用 `FinalizeTrigger` 收 `__del__`
  是同一类做法，但 guard 不复活对象，因此不需要 Java `finalize()`。
- `__del__` 仍然不运行（硬墙 §2 不变）。要跑 `__del__` 必须把对象在终结时拿回来（Jython2 的
  `FinalizeTrigger` 依赖 Java `finalize()` 的复活语义）；Java 的 `Cleaner` 明确不提供复活，
  所以本轮不伪造。资源 guard 是 `__del__` 语义中**唯一不需要对象本身**的那部分。
- 已落地的三处：`_socket.socket` 的 descriptor guard、`PyFileIO` 的 descriptor guard、
  阻塞等待前的一次 `Finalization.collect()`。直接结果：
  `test_httpservers` 由 timeout 转 FAILED（93 例 1E/4S，1 例是无关的 `os.geteuid` 缺口），
  `socketpair` 丢弃一端后对端能读到 EOF，`detach()`/`dup()` 的所有权转移不误关。

## 1. 影响面

CPython 的清理分成三层，本运行时的现状也不同：

| 站点 | CPython 的触发 | 本运行时现状 | 症状 |
|---|---|---|---|
| `_socket.socket` → `Handle` | `sock_dealloc` | `HANDLES` 是强表；Python 包装对象无 `__del__`，guard 在本轮前不存在 | 丢弃包装对象后 channel/fd 永不关；对端等不到 EOF；`socketpair` 一端泄漏 |
| `PyFileIO`（`open()`/`os.fdopen`） | `fileio_dealloc` | 只有显式 `close()`；本轮前无 guard | `open()` 不 close 时 `RandomAccessFile`/Fds 槽泄漏 |
| `io.BufferedReader`/`BufferedWriter`/`TextIOWrapper` | `_io` 的 `__del__` 先 flush 再 close | `IoBases.finalize` 存在但没人调用；底层 guard 关 fd 时**不 flush** | fd 能关，缓冲数据可能丢（具名余项） |
| Python 类里的 `__del__` | `tp_finalize` / refcount | 完全不运行 | `test_gc` 34F/7E、`test_futures2` 等余项；硬墙 §2 |
| `weakref.ref(callback)` | 引用归零即回调 | `Weakref.drainDeaths()` 只在显式 `gc.collect()` 后扫描 | 不在 `gc.collect()` 前的回收看不到回调；`test_weakref` 部分余项 |
| async generator finalizer | `_PyGen_Finalize` | `PyAsyncGenerator.drainDeaths()` 只在显式 `gc.collect()` | 已在 M6-c 具名；时机偏差 |
| 生成器 / 循环引用收尾 | refcount + 循环 GC | JVM 自行回收循环；无 `__del__`/`close` 钩子 | 依赖 `__del__` 的收尾不执行 |
| `socket.shutdown()` 等 EOF | 对端 `close()` | 对端靠 refcount 关；本运行时对端可能永远不关 | 服务器 handler 线程阻塞，`join()`/`shutdown()` 等不到结束 |
| `os.open` → Fds | `close(fd)` | Fds 槽强引用；只有显式 `os.close` | 进程内 fd 泄漏（本轮未加 guard） |
| `ssl`/`mmap`/`select` | 各自的 dealloc | `ssl` 坐在 socket 上，随 socket guard 受益；`mmap`/`select` 未覆盖 | 具名余项 |

**已知具体受害者**（本轮实测）：

- `test_httpservers` 旧账记 timeout：`RequestHandlerLoggingTestCase.test_get` 里
  `self.con.getresponse()` 的临时 `HTTPResponse` 在 CPython 中立刻 `__del__ → close()`，
  其 `fp` 释放后 `socket` 的 `_io_refs` 归零，`_real_close()` 才真正关；
  本运行时 `HTTPConnection.close()` 只把 socket 标成 `_closed`，channel 仍在，
  服务器 `handle_one_request` 等 keep-alive 的下一行，`tearDown` 的 `server_close()` 永远等 handler 线程。
- `socket.socketpair()` 丢弃一端（`del b`）后 `gc.collect()`，对端 `recv` 仍超时；
  CPython 在同一位置返回 `b''`。
- `detach()`/`dup()` 是同一问题的另一面：所有权转移后旧包装对象不能替新持有者关 fd。

## 2. 现有机制各自的行为

- **`Weakref`**：`LIVE` 是 `ArrayList<WeakReference<Holder>>`，`drainDeaths()` 在
  `gc.collect()` 里扫描并回调。没有 `ReferenceQueue` 线程，因此「不在 `gc.collect()` 前兑现」
  是它自己写明的偏差。Jython2 的 `_weakref` 则用 `ReferenceQueue` + reaper 线程，
  回调可以在任意 GC 后发生；两者共同的限制是都拿不回已经被清掉的 referent。
- **`PyAsyncGenerator.Death`**：`WeakReference<PyAsyncGenerator> viewer` + 强引用 `PyGenerator engine`。
  这是本运行时已有的「对象已死、但引擎还要收尾」范式：**弱引用只用来观察死亡，强的部分只留引擎**。
  `Finalization` 借用的是同一思路的简化版：guard 只留资源，不留对象。
- **`IoBases.finalize`**：作为 `_io._IOBase.__del__` 的行存在，但没有任何 GC 路径调用它；
  显式 `close()` 走的是各层自己的 `close`。
- **`PyObject`**：没有 Jython2 的 `JyAttribute` 侧表，也没有 `finalizer` 字段；
  `PyInstance` 之外的对象无法挂终结器。因此本轮不往 `PyObject` 加字段，guard 放在
  资源所有者（`PyFileIO`）和 socket 包装对象的 Java 侧注册表里。
- **Java `finalize()`/`Cleaner`**：项目此前明确没有用。`Cleaner` 的清理动作不得引用被清理对象，
  正好适合关资源；`finalize()` 能复活但已被 JEP 421 标记为待移除，且项目硬墙写明不伪造
  `__del__` 的时机，故本轮两者都不引入。

## 3. 可落地做法（本轮实现）

### 3.1 `Finalization`：phantom guard + 同步 drain + 显式 cancel

新增 [`Finalization`](../../runtime/src/main/java/org/python/core/Finalization.java)：

- `register(PyObject owner, Runnable cleanup)`：为 owner 建一个 `PhantomReference`，
  放进 `ReferenceQueue`；`LIVE` 强持有 guard 本身（不持有 owner）。
- daemon reaper 线程 `QUEUE.remove()` 后执行 cleanup；`gc.collect()` 末尾调用
  `drainDeaths()` 同步兑现，保证 `collect()` 返回时资源已关。
- `Registration.cancel()`：`close()`/`detach()` 在移交所有权前取消 guard；
  guard 内部用 CAS 保证「执行」和「取消」恰好发生一个。
- **约束写进 API 注释**：cleanup 只能捕获资源，不能捕获 owner（包括 `this::close` 这种绑定方法），
  否则 owner 永远可达，guard 永远不触发。

### 3.2 socket：包装对象死亡时关 descriptor

- `_socket.socket` 的 `__slots__` 增加 `_finalizer`；`__init__` 末尾调用
  `_jy3_finalize(self, fd)`。Java 侧 `SocketModule.registerFinalizer` 用
  `Finalization.register(owner, () -> closeFdQuietly(fd))`，token 存进 `FINALIZERS`。
- `close()` / `detach()` 先 `_jy3_cancel_finalize(token)`，再按原逻辑关/交出 fd。
- `closeFdQuietly` 是新加的幂等版本：fd 已被 `os.close()` 或另一个 `dup` 关掉时静默返回；
  `closeFd` 仍保留 `EBADF` 语义。
- `dup`/`accept`/`socketpair` 都通过 `socket(...)` 构造，自动各自注册；`detach` 后新包装对象
  重新注册，旧 guard 已取消，因此不会误关。

### 3.3 文件：`PyFileIO` 死亡时关 descriptor

- `PyFileIO` 在 `closefd=True` 时注册 guard；cleanup 只捕获 `InputStream`/`OutputStream`/
  `RandomAccessFile` 和一个 `AtomicInteger cleanupFd`（`fileno()` 迟到登记 fd 时更新）。
- `close()` 先取消 guard 再走原有 flush/close；`closefd=False` 的三个标准流不注册。
- `open(fd, closefd=True)` / `forDescriptor` 的共享 Fds 槽由 `Fds.closeQuietly(fd)` 关闭；
  若 `fileno()` 尚未登记，则直接关 `RandomAccessFile`/流。
- **具名余项**：缓冲写层被 GC 时只关 fd、不 flush。要 flush 必须像 `PyAsyncGenerator.Death`
  那样把缓冲状态从 `this` 里拆出来，或者走 `__del__` 的复活路径；本轮不做。

### 3.4 阻塞等待前的最后一次机会

- `ThreadHandle.await()` 与 `Lock.acquire()` 的无界等待在超过 20ms 仍未完成时请求一次
  `Finalization.collect()`（`System.gc()` + `drainDeaths()`），且只在 `hasLive()` 为真时做。
- `collect()` 有 100ms 全局冷却：锁等待遍布解释器，若每个等待都全 GC，任何长期打开的文件
  都会把程序拖慢。等待者在冷却窗口内会在下一个 10ms 切片重试；每个窗口最多一次全 GC。
- 理由：worker 阻塞在 socket/pipe 上时不分配对象，JVM 没有理由回收；主线程在 `join()`/
  `Event.wait()` 里空等时也没有分配。没有这一次显式收集，「对象已死但 guard 未跑」就永远等不到。
- 只对**无界**等待做一次；带 timeout 的 join/acquire 有截止时间，不会永久挂起，不值得为它
  付一次全 GC。
- 这解释了 `test_httpservers` 的修复：`server_close()` join handler 线程 → 20ms 后一次收集
  → 丢弃的 `HTTPResponse`/`SocketIO`/`socket` 被回收 → guard 关 channel → handler 读到 EOF。

## 4. 实测

| 检查 | 本轮前 | 本轮后 |
|---|---|---|
| `test_httpservers` 全套 | timeout（0 例） | **FAILED 93 例 1E/4S，52.7s**（1E 为 `os.geteuid` 缺失，与资源无关） |
| `RequestHandlerLoggingTestCase.test_get` | 挂起 | OK（0.11s） |
| `socketpair` 丢弃一端 + `gc.collect()` | 对端 timeout | 对端 `recv b''` |
| `detach()` 后旧包装对象 GC | — | 新持有者可 `recv b'x'` |
| `dup()` 后丢弃一个编号 + `gc.collect()` | — | 另一个编号仍可 `recv b'y'` |
| `test_socket` | 749 例 8F/23E/505S | 同左（无回归） |
| `test_fileio` | 100 例 13F/4E/3S | 同左（无回归） |
| `test_gc` | 59 例 34F/7E/7S | 同左（`__del__` 未动，符合预期） |

## 5. 余项与下一步

1. **`__del__` 的确定性终结（硬墙 §2）**：若要做，按 Jython2 的 `FinalizeTrigger` 路线——
   在对象内部挂一个持有强引用、自身实现 `finalize()` 的 trigger，JVM 终结线程调用
   `__del__`。代价是引入 Java finalization（JEP 421 待移除、时机不承诺）和 GIL 取得；
   本轮的事故面（fd/socket）不需要它，故不混在一起做。
2. **缓冲写 flush**：给 `PyBufferedReader` 的写缓冲建一个独立的可共享状态，guard 在关 fd 前
   flush；或等待 `__del__` 路径。
3. **其余资源所有者**：`os.open` 的 Fds 槽、`mmap`、`select` 的 selector、`subprocess` 的管道。
   它们可以复用 `Finalization`，只需确认 cleanup 不捕获 owner。
4. **weakref 回调与 asyncgen finalizer**：仍只在 `gc.collect()` 兑现。它们要跑 Python 代码，
   不能直接搬到 reaper 线程；若要与资源 guard 统一，需要在主线程的 drain 点合并。
5. **guard 的代价**：每个 socket/file 一次 `PhantomReference` 分配；阻塞等待处的 `System.gc()`
   是显式收集，属于「没有引用计数」的权宜，不是长期答案。
