# 实现状态 · Android 多视图 / 无 Surface 提前启动（M1 + M1.5 引擎侧）

> 代码位置：`C:\Work\Godot\godot-4.8`（worktree，分支 `hmi/multiview-m1`）
> 基线：Godot `4.8-stable` · Vulkan · 设计见 `ANDROID_MULTIVIEW_RENDER_SERVICE_PLAN.md` / `ANDROID_MULTIVIEW_M1_TASKS.md` / `ANDROID_MULTIVIEW_EARLY_BOOT.md`
> 状态：**引擎 C++ 与 Android Java/Kotlin 已实现并编译通过；尚未在真机运行（测试壳/APK 未构建）。**
> **记忆/交接文档：`C:\Work\Godot\ANDROID_MULTIVIEW_MEMORY.md`（每次执行前先读，步骤日志在 §8）。**

---

## 1. 已实现行为

### 1.1 多窗口（M1）

- `DisplayServerAndroid` 新增 `windows` 表（`WindowData`），支持：
  - `create_sub_window` / `show_window` / `delete_sub_window`；
  - `get_window_list`、`window_get_size`、`window_set_size`、`window_can_draw`、`can_any_window_draw`、`window_is_focused`、`window_attach_instance_id` 等全部按窗口工作；
  - 去掉 9 处 `ERR_FAIL_COND(p_window != MAIN_WINDOW_ID)`；
  - `window_set_mouse_passthrough` 覆盖为空实现（否则每个原生 `Window` 创建都会报错）；
  - `window_set_mode` 仅主窗口生效（避免子窗口切换沉浸模式）；
  - `window_set_flag`/`window_get_flag` 按窗口记录位图。
- `create_sub_window` 只在 `render_service/enabled && rendering_driver=="vulkan"` 时可用；否则 `FEATURE_SUBWINDOWS` 为 false，`Window` 保持 embedded 行为。
- `attach_surface` / `detach_surface` / `resize_surface`：
  - 子窗口：`ANativeWindow_acquire` → `window_create` → `window_set_size` → `screen_create`；解绑顺序 `screen_free`（内部 stall）→ `window_destroy` → `ANativeWindow_release`；
  - 主窗口：先 detach 旧 surface，再 `set_native_window` + 幂等 `reset_window`；
  - resize 只更新尺寸，swapchain 由 `screen_prepare_for_drawing` 的 `resize_required` 重建。
- `RendererViewport::draw_viewports` 增加 `window_can_draw` 守卫：未附着 Surface / 不可见的视图不渲染、不 blit。
- 输入：每个窗口一个 `AndroidInputHandler`，`InputEventScreenTouch/Drag` 带 `window_id`，`DisplayServerAndroid::_dispatch_input_events` 按 `window_id` 分发；新增 `GodotLib.dispatchTouchEventForWindow`。

### 1.2 无 Surface 提前启动（M1.5）

- `RenderingDevice`：
  - `is_main_instance = (singleton == this)`（不再要求主窗口）；
  - `frame_count = is_main_instance ? max(2, frame_queue_size) : 1`；
  - `create_local_device` 显式用 `INVALID_WINDOW_ID` 初始化（离屏设备无需 surface）。
- `DisplayServerAndroid`：
  - 构造函数允许无 `ANativeWindow`：无 surface 时用 `p_resolution` 初始化主窗口尺寸，`rendering_device->initialize(context, INVALID_WINDOW_ID)`，不创建 `VkSurface`/swapchain；
  - 有 surface 时保持原路径；
  - GLES3 路径保持单窗口行为（`surface_attached=true`、`can_draw=true`）。
- `reset_window()` 幂等：没有 context window 时不 `screen_free`/`window_destroy`；无 surface 时直接返回。
- `attach_surface(MAIN)` 支持首次 attach / 重建；`detach_surface(MAIN)` 释放 swapchain/VkSurface 与 `ANativeWindow`，引擎继续运行。
- `GodotLib.resize` / `newcontext` 路由到 `attach_surface`/`resize_surface`，并在 JNI 引用转移后 `ANativeWindow_release`。
- `OS_Android::set_native_window` 增加 acquire/release（修复 surface 重建泄漏）。
- `RendererCompositorRD::set_boot_image_with_stretch` 在无 surface 时跳过启动画面。
- Java：新增 `GodotRenderLoop`（无 `SurfaceView` 的渲染线程，持续 `GodotLib.step()`）；`Godot.startHeadlessRenderLoop(host)` / `stopHeadlessRenderLoop()` / `isHeadlessRenderLoopRunning()`；`runOnRenderThread` 优先投递到 headless loop；`Godot.onDestroy` 支持 headless 退出。
- 无窗口降耗：`OS_Android::main_loop_iterate` 在 `render_service/enabled` 且 `!can_any_window_draw()` 时按 `render_service/idle_fps`（默认 15）节流。

### 1.3 新增/修改的项目设置

```ini
[render_service]
enabled=true          ; 开启多窗口/无 Surface 启动；默认 false
idle_fps=15           ; 无可见窗口时循环帧率；默认 15

[display]
window/frame_pacing/android/enable_frame_pacing=false   ; 多视图/服务模式必须关闭 Swappy

[rendering]
rendering_device/driver.android="vulkan"
```

### 1.4 M2 服务化（新增）

- 引擎：
  - `DisplayServer::bind_window_to_client(client_id, window)` / `get_window_id_for_client(client_id)`（默认 no-op，Android 实现）；
  - `Window.bind_to_client(client_id)`（GDScript 可调用）；
  - Android 用 `Mutex` 保护的 `client_windows` 映射，JNI `GodotLib.getBoundViewWindowId(clientId)` 可跨线程读取。
- `GodotService`：
  - 引擎改为 `startHeadlessRenderLoop`（不创建 Surface/`onInitRenderView`）；
  - 新增 `MSG_CREATE_VIEW`、`MSG_ATTACH_VIEW_SURFACE`、`MSG_RESIZE_VIEW_SURFACE`、`MSG_DETACH_VIEW_SURFACE`、`MSG_SEND_TOUCH`；
  - `attachWhenBound` 每 100ms 轮询 `clientId -> windowId`，最多 5s；
  - `sendTouch` 把 `MotionEvent` 转成 `dispatchTouchEventForWindow` 参数。
- 客户端库：`GodotRenderClient`（Messenger 封装，绑定/初始化/创建视图/attach/resize/detach/触摸）。
- 测试 Activity：`RenderServiceTestActivity`（SurfaceView + 绑定服务 + attach/touch；由测试工程 manifest 声明）。
- 测试工程：`C:\Work\Godot\multiview_test`（`project.godot`/`main.tscn`/`main.gd`/manifest 片段/README）。

**真机结果（2026-12-14）**：设备 `6e361c4e` 上已打通 Service headless → client Surface → 出图。  
- `window_id=1`，`bind_to_client(1)` 成功，客户端 `ATTACHED`；  
- 截图 `C:\Work\Godot\m2_final.png` 显示共享 World3D 的旋转立方体；  
- 触摸 `[M2] client touch pos=(1280,638)`；后台/返回 `DETACHED → ATTACHED` 正常。  
- 关键修复：`_ready` 中改为 `add_child(client_view)` 挂到已在树内的 `Main`（不要挂 `SceneTree.root`）；`force_native` 必须在隐藏时设置；无 Surface 时 `get_godot_view()` 为空需判空。

### 1.5 多 SurfaceView / 多相机（真机验证）

- `GodotService` 视图状态改为 `HashMap<clientId, ViewState>`，同一客户端可同时 attach 多个 Surface。
- 客户端 APK 并排 3 个 `SurfaceView`，创建 clientId 1/2/3，分别 attach 到 `windowId` 1/2/3。
- 测试工程 3 个 `Window`：1/2 共享 `World3D` 不同相机；3 使用独立 `World3D`（自建环境/灯/红盒）。
- 真机结果：`ATTACHED clientId=1/2/3`；截图 `C:\Work\Godot\m2_multi_final.png`（两列共享世界 + 一列独立世界）；三列触摸分别路由到对应 window。
- 客户端 APK：`C:\Work\Godot\multiview_client\app\build\outputs\apk\debug\app-debug.apk`（850,629 bytes）。

### 1.6 收尾：前台服务 / 每视图 FPS / SCVH

- 前台服务：`GodotService.onCreate` 调 `startForeground`（渠道 `godot_render_service`）；manifest 增加
  `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`，service 标
  `foregroundServiceType="specialUse"` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE=render_service`。
  真机 `dumpsys` 验证 `isForeground=true`。
- 每视图 `render_interval`：`DisplayServer::window_set/get_render_interval`、Android `WindowData.render_interval`、
  `Window.render_interval`（GDScript 1..8）；`RendererViewport::draw_viewports` 按窗口跳帧。
  测试工程 client 1/2/3 设为 1/2/3。
- SCVH：`MSG_WRAP_ENGINE_WITH_SCVH` 在 headless（无 `godot.containerLayout`）时由服务创建
  `SurfaceView` 容器，经 `SurfaceControlViewHost` 返回 `SurfacePackage`，并把其 Surface attach 到 MAIN。
- 本机二次构建/安装后仍为 3 视图出图（`C:\Work\Godot\m2_final2.png`）。

### 1.7 M3：多客户端 / 投影 / 输入 / 触摸交互

- 多客户端：`GodotService` 改为 `HashMap<IBinder, RemoteListener>`，按连接回复；`views` 按 clientId 全局唯一；
  客户端死亡用 `IBinder.linkToDeath` 清理该连接的视图。第二客户端 `com.godot.renderclient.b` 的 clientId 4..6。
- 投影：`Window.world_to_screen(Vector3)` / `Window.screen_to_world(Vector2, depth=1)`（绑定到 `Camera3D`）。
- 输入：`AndroidInputHandler` 的鼠标/按键事件带 `window_id`；新增 JNI
  `dispatchMouseEventForWindow` / `dispatchKeyEventForWindow`；服务 `MSG_SEND_MOUSE` / `MSG_SEND_KEY`。
- 客户端：鼠标 generic motion/scroll、键盘 `dispatchKeyEvent` 转发；SCVH 模式通过 `SurfaceView.setChildSurfacePackage` 显示。
- 测试工程：6 个视图（两个客户端各 3 个），触摸单指旋转/双指缩放，`view_input.gd` 打印每窗口键鼠，
  黄色 `P` 标记验证 `world_to_screen`。
- 真机：A/B 同时 `ATTACHED 1..6`；kill A 后 `Client died; detached clientId=1/2/3`，B 保持；键盘/滚轮路由到 client 4；
  SCVH `SCVH_CREATED` + `attachSurface(main) ok=true` 出图。


---

## 2. 变更文件

| 文件 | 内容 |
|---|---|
| `platform/android/display_server_android.h/.cpp` | WindowData/多窗口、attach/detach/resize、无窗口构造、幂等 reset、每窗口回调/尺寸/flag/输入分发 |
| `platform/android/java_godot_lib_jni.cpp` | `attachSurface/resizeSurface/detachSurface/dispatchTouchEventForWindow`；resize/newcontext 路由；每窗口 input handler |
| `platform/android/android_input_handler.h/.cpp` | `window_id` 与事件携带 window id |
| `platform/android/os_android.cpp` | `set_native_window` 引用计数；无窗口 idle 节流 |
| `platform/android/java/lib/.../GodotLib.java` | 新增 native 声明 |
| `platform/android/java/lib/.../Godot.kt` | headless loop API、`runOnRenderThread` 路由、`onDestroy` headless 分支 |
| `platform/android/java/lib/.../GodotRenderLoop.kt`（新） | 无 Surface 渲染线程 |
| `servers/rendering/rendering_device.cpp` | `is_main_instance`/`frame_count`/`create_local_device` |
| `servers/rendering/renderer_viewport.cpp` | `window_can_draw` 守卫 |
| `servers/rendering/renderer_rd/renderer_compositor_rd.cpp` | 启动画面守卫 |
| `core/config/project_settings.cpp` | `render_service/enabled`、`render_service/idle_fps` |
| `servers/display/display_server.h` | `bind_window_to_client`/`get_window_id_for_client` 默认 no-op |
| `scene/main/window.h/.cpp` | `Window.bind_to_client` |
| `platform/android/java_godot_lib_jni.cpp` | `getBoundViewWindowId` |
| `platform/android/java/lib/.../service/GodotService.kt` | headless 启动 + 视图消息协议 |
| `platform/android/java/lib/.../service/GodotRenderClient.kt`（新） | 客户端 Messenger 封装 |
| `platform/android/java/lib/.../service/RenderServiceTestActivity.kt`（新） | M2 测试 Activity |
| `C:\Work\Godot\multiview_test`（新） | 测试工程（GDScript + manifest 片段 + README） |

---

## 3. 构建验证（本机）

环境：Windows + MSVC 2022、NDK 27.3（临时 junction 为 `29.0.14206865`）、Android SDK 35/36、JDK = Android Studio JBR、SCons 4.11.1、zstandard。

```powershell
# C++（Android arm64 template_debug）
$env:ANDROID_NDK_ROOT='C:\Users\Administrator\AppData\Local\Android\Sdk\ndk\29.0.14206865'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
cd C:\Work\Godot\godot-4.8
python -m SCons platform=android target=template_debug arch=arm64 -j12
# -> scons: done building targets.  (libgodot_android.so 生成)

# Kotlin/Java（lib 模块）
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
cd platform\android\java
# 使用本机缓存的 Gradle 8.14.5（wrapper 下载被网络拦截）
& "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.14.5-bin\3w1tvbe412g1z3jsd16ketrw6\gradle-8.14.5\bin\gradle.bat" `
  :lib:compileTemplateDebugKotlin --no-daemon --console=plain
# -> BUILD SUCCESSFUL
```

> 注：`ndk\29.0.14206865` 是指向 `27.3.13750724` 的本地 junction，仅为让 4.8 的版本检测通过；正式构建请安装 NDK 29.0.14206865，不要依赖该 junction。

**M2 测试 APK（已生成）**

```powershell
# 1) 生成 pck（官方 4.8 editor，需先 --import）
& 'C:\Work\Godot\Godot_v4.8-stable_win64_console.exe' --headless `
  --path 'C:\Work\Godot\multiview_test' --export-pack 'Android' 'C:\Work\Godot\multiview_test\game.pck'

# 2) 构建 APK（app 模块已包含 test Activity/Service + 本分支 lib）
& $gradle :app:assembleStandardDebug --no-daemon --console=plain
# -> app\build\outputs\apk\standard\debug\android_debug.apk (29.4 MB)
```

APK：`C:\Work\Godot\godot-4.8\platform\android\java\app\build\outputs\apk\standard\debug\android_debug.apk`
pck：`C:\Work\Godot\multiview_test\game.pck`

---

## 4. 尚未完成（下一步）

1. **真机验证**：本机 `adb devices` 为空，APK 未安装；M1/M1.5/M2 的运行时 DoD 均未执行。
   启动命令见 `C:\Work\Godot\ANDROID_MULTIVIEW_MEMORY.md` §6。
2. **M2 收尾**：`GodotService` 前台通知、客户端死亡清理、SCVH 分支（当前用客户端 Surface）、多客户端（当前单客户端）。
3. **Swappy/Perfetto/AccessKit** 可选依赖未安装；本机构建关闭 Swappy（多视图要求）。
4. 未提交 git commit（分支 `hmi/multiview-m1` 工作区改动）。

---

## 5. 真机测试建议顺序

1. 用该分支构建 Android 导出模板/APK（项目设置 `render_service/enabled=true`、Swappy 关）。
2. M1：主 Activity 创建第 2 个 `SurfaceView`，`surfaceCreated` 时 `godot.runOnRenderThread { GodotLib.attachSurface(surface, 1, w, h) }`；GDScript 先创建 `Window`（`force_native=true`、`world_3d=共享世界`）并记录 `get_window_id()`。
3. M1.5：Activity 只 `godot.initEngine(...)` + `godot.startHeadlessRenderLoop(this)`，30s 后创建 `SurfaceView` 并 `attachSurface(surface, 0, w, h)`；观察 `Engine.get_frames_drawn()` 与日志。
4. 监控：`adb logcat -s godot:V AndroidRuntime:E`、`dumpsys meminfo`、`/proc/<pid>/fd`。
