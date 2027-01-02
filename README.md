# ChunkJS

<img src="src/main/resources/icon.png" width="128" alt="ChunkJS icon">

ChunkJS 是一个 KubeJS 附属模组，为服务端脚本提供**区块**与 **MCA 区域文件**的运行时操作能力：
查询/卸载/刷新区块，删除/导出/导入单个或批量区块与矩形区域，异步分批作业，以及导出/导入/复制/删除整个 MCA 区域。

API 参考见 [API.md](API.md)。

## 支持的版本

| Minecraft | 加载器 | KubeJS | Java |
|-----------|--------|--------|------|
| 1.20.1 | Forge 47.x | 2001.x（KubeJS 6） | 17 |
| 1.21.1 | NeoForge 21.1.x | 2101.x（KubeJS 7） | 21 |

工程使用 [Stonecutter](https://stonecutter.kikugie.dev/) 维护单份源码、多版本构建。

## 安装

把对应版本的 jar 放进服务端 `mods/`，同时安装对应版本的 KubeJS：

- `ChunkJS-1.20.1-forge-<version>.jar` → Forge 1.20.1 + KubeJS 2001.x
- `ChunkJS-1.21.1-neoforge-<version>.jar` → NeoForge 1.21.1 + KubeJS 2101.x

## 使用

在 KubeJS 服务端脚本中直接调用全局对象 `ChunkJS`：

```js
// 区块
ChunkJS.deleteChunk("minecraft:overworld", 10, -5)
ChunkJS.exportChunk("minecraft:overworld", 10, -5, "backup/chunk.nbt")
ChunkJS.importChunk("minecraft:overworld", 10, -5, "backup/chunk.nbt")
ChunkJS.clearDroppedItems("minecraft:overworld", 10, -5)

// 区域
ChunkJS.exportRegion("minecraft:overworld", 0, 0, "regions/backup")
ChunkJS.importRegion("minecraft:overworld", "regions/backup/r.0.0.mca", 0, 0)
ChunkJS.copyRegion("minecraft:overworld", "regions/backup/r.0.0.mca", 0, 0)
ChunkJS.deleteRegion("minecraft:overworld", 0, 0)

// 查询与诊断
ChunkJS.getChunkInfo("minecraft:overworld", 0, 0)
ChunkJS.getRegionInfo("minecraft:overworld", 0, 0)
ChunkJS.listChunks("minecraft:overworld", 0, 0)
ChunkJS.getRegionBlockers("minecraft:overworld", 0, 0)

// 卸载 / 客户端刷新
ChunkJS.unloadChunk("minecraft:overworld", 0, 0)
ChunkJS.unloadRegion("minecraft:overworld", 0, 0)
ChunkJS.refreshChunk("minecraft:overworld", 0, 0)

// 批量与矩形区域
ChunkJS.exportChunks("minecraft:overworld", [0, 1], [0, 1], "backup/chunks")
ChunkJS.deleteChunks("minecraft:overworld", [0, 1], [0, 1])
ChunkJS.exportArea("minecraft:overworld", 0, 0, 15, 15, "area_backup")
ChunkJS.importArea("minecraft:overworld", "area_backup", 500, 0)

// 异步分批作业（每 tick 1 个区块）
var job = ChunkJS.deleteChunksAsync("minecraft:overworld", xs, zs)
ChunkJS.jobStatus(job)
ChunkJS.cancelJob(job)
```

相对路径以 `<服务端>/config/chunkjs/` 为根目录，也可以使用绝对路径。区域操作要求目标区域完全卸载（没有玩家、强制加载票据等）。

## 构建

需要 JDK 17 与 JDK 21（由 Gradle toolchain 自动选择）：

```bash
./gradlew :1.20.1-forge:build
./gradlew :1.21.1-neoforge:build
```

产物在 `versions/<version>/build/libs/`。

切换/构建某个版本也可先设置 Stonecutter 活动版本（`stonecutter.gradle.kts`）：

```kotlin
stonecutter active "1.20.1-forge"
```

## 许可

All Rights Reserved（ARR）。未经许可不得二次分发或用于商业用途。
