# ChunkJS API v1.6.0

ChunkJS 为 KubeJS 服务端脚本提供区块和 MCA 区域文件操作。除查询类函数外，所有操作函数返回布尔值。

相对路径以 `<服务端>/config/chunkjs/` 为根目录；也可以使用绝对路径。

## 区块

```js
ChunkJS.deleteChunk("minecraft:overworld", 10, -5)
ChunkJS.exportChunk("minecraft:overworld", 10, -5, "backup/chunk.nbt")
ChunkJS.importChunk("minecraft:overworld", 10, -5, "backup/chunk.nbt")
ChunkJS.clearDroppedItems("minecraft:overworld", 10, -5)
```

- `deleteChunk` 清空区块在 MCA 中的记录；如果区块当前已加载，会同时清空内存里的方块，客户端立即可见。区块下次重新加载时会重新生成地形。如果区块在删除时仍处于加载 / 卸载保存队列中，ChunkJS 会先记下这次删除，等区块真正离开内存后再把磁盘记录删一次，避免延迟的卸载保存把区块写回来。
- `exportChunk` 优先从内存序列化已加载区块，未加载区块则从磁盘读取。输出为压缩 NBT。
- `importChunk` 加载目标区块，清空后用原版 `setBlock` 管道放置源区块的方块和方块实体，随后写回磁盘。`force`、`mode` 参数仅为兼容旧脚本保留，实际行为一致。
- `clearDroppedItems` 移除区块范围内的掉落物实体，适合在 `deleteChunk` / `importChunk` 之后调用。

`importChunks(dimension, paths[], chunkXs[], chunkZs[])` 用于批量导入。三个数组必须长度一致，所有区块都成功处理时才返回 true。
每个区块先完成清空、放置方块与方块实体 NBT、写盘；所有区块处理完后再统一发送方块实体数据包。

## 查询与诊断

查询函数返回 Java 的 Map / 数组，在 KubeJS (Rhino) 里可以直接用属性或 `[]` 读取字段：

```js
var info = ChunkJS.getChunkInfo("minecraft:overworld", 0, 0)
console.log("loaded=" + info.loaded + " onDisk=" + info.onDisk + " status=" + info.status)
```

### ChunkJS.getChunkInfo(dimension, chunkX, chunkZ)

返回单个区块的状态：

| 字段 | 说明 |
|------|------|
| `dimension`, `chunkX`, `chunkZ`, `regionX`, `regionZ` | 位置信息 |
| `loaded` | 当前是否在内存中加载 |
| `onDisk` | 区域文件里是否有该区块的记录 |
| `status` | 区块状态（如 `minecraft:full`），未知时为 null |
| `blockEntityCount` | 方块实体数量（取内存或磁盘 NBT） |
| `entityCount` | 已加载区块内的实体数量；未加载时为 -1（实体不在区块 NBT 里） |
| `inhabitedTime`, `lastUpdate` | 区块 NBT 中的居住时间与最后更新时间（tick） |

### ChunkJS.getRegionInfo(dimension, regionX, regionZ)

返回区域文件信息：`dimension, regionX, regionZ, path, exists, fileSize, chunkCount, loadedChunks, externalFiles, externalBytes`。

其中 `chunkCount` 直接读取区域文件头部位置表统计（不打开区域文件句柄），`externalFiles` / `externalBytes` 是该区域的外部 `.mcc` 文件。

### ChunkJS.listChunks(dimension, regionX, regionZ)

返回区域内所有「在磁盘上或已加载」的区块数组，每个元素 `{chunkX, chunkZ, onDisk, loaded}`。

### ChunkJS.getRegionBlockers(dimension, regionX, regionZ)

返回阻止该区域卸载/替换的因素：

| 字段 | 说明 |
|------|------|
| `loadedChunks` | 区域内已加载区块数 |
| `playerCount`, `players` | 区域内的玩家数量与名字数组 |
| `forcedChunks` | 区域内的强制加载（forceload）区块数 |
| `spawnChunks` | 区域落在世界出生点保护范围内的区块数（主世界；1.21.1 读取 `spawnChunkRadius` 游戏规则，1.20.1 固定 11 区块） |
| `blocked` | 是否存在玩家 / 强制加载 / 出生点保护 |

```js
var blockers = ChunkJS.getRegionBlockers("minecraft:overworld", 0, 0)
if (!blockers.blocked) {
    console.log("区域 0,0 可以安全卸载")
}
```

## 卸载与客户端刷新

### ChunkJS.unloadChunk(dimension, chunkX, chunkZ)

请求卸载一个已加载区块。以下情况会拒绝并返回 false：区块未加载、区块内有玩家追踪、区块被强制加载、区块位于主世界出生点保护范围。返回 true 表示已排入卸载队列，真正的保存与卸载会在之后的 tick 里由原版区块系统完成。

### ChunkJS.unloadRegion(dimension, regionX, regionZ)

对区域内所有已加载区块调用卸载；全部成功调度时返回 true（区域内没有已加载区块也算成功）。

### ChunkJS.refreshChunk(dimension, chunkX, chunkZ)

向正在追踪该区块的所有玩家重发完整区块包（方块 + 光照）和方块实体数据，用于修复客户端与服务器不一致。区块未加载时返回 false；没有玩家追踪时直接返回 true。

```js
ChunkJS.refreshChunk("minecraft:overworld", 10, -5)
```

## 批量与区域导出导入

### ChunkJS.exportChunks(dimension, chunkXs[], chunkZs[], destDir)

把列表里的每个区块导出为 `destDir/chunk_<x>_<z>.nbt`，全部成功返回 true。

### ChunkJS.deleteChunks(dimension, chunkXs[], chunkZs[])

批量删除列表里的区块（语义同 `deleteChunk`），全部成功返回 true。

### ChunkJS.exportArea(dimension, minChunkX, minChunkZ, maxChunkX, maxChunkZ, destDir)

导出闭区间矩形内所有存在的区块：每个区块一个 `chunk_<x>_<z>.nbt`，并写一个 `manifest.json`（格式版本、维度、矩形范围、导出/跳过/失败数量）。既未加载也不在磁盘上的空区块会被跳过。单次最多 65536 个区块。

### ChunkJS.importArea(dimension, sourceDir, offsetChunkX, offsetChunkZ)

读取 `sourceDir` 下所有 `chunk_<x>_<z>.nbt`，按 `(x + offsetChunkX, z + offsetChunkZ)` 导入。偏移为 `0, 0` 表示原地恢复，非零偏移表示整片区域平移。使用与 `importChunks` 相同的逐个区块导入流程。

```js
// 导出一片 16x16 区块并搬到 +500 区块之外
ChunkJS.exportArea("minecraft:overworld", 0, 0, 15, 15, "area_backup")
ChunkJS.importArea("minecraft:overworld", "area_backup", 500, 0)
```

## 异步分批作业

分批作业把大列表拆成每 tick 处理若干区块的任务，避免一次性阻塞服务端主线程。作业在服务端 tick 中执行，服务端重启后清空。

```js
var jobId = ChunkJS.importChunksAsync(
    "minecraft:overworld",
    ["backup/a.nbt", "backup/b.nbt"],
    [100, 101],
    [200, 200]
)                                  // 每 tick 1 个区块
console.log(ChunkJS.jobStatus(jobId))
```

- `importChunksAsync(dimension, paths[], chunkXs[], chunkZs[])` / `importChunksAsync(..., perTick)`：异步导入，返回作业 id（失败返回 -1）。`perTick` 默认 1，范围 1–64。
- `deleteChunksAsync(dimension, chunkXs[], chunkZs[])` / `deleteChunksAsync(..., perTick)`：异步删除，返回作业 id。
- `jobStatus(jobId)`：返回进度对象，未知 id 返回 null。

  | 字段 | 说明 |
  |------|------|
  | `id`, `type`, `dimension` | 作业 id、类型（`import` / `delete`）、维度 |
  | `total`, `processed`, `succeeded`, `failed` | 总数、已处理、成功、失败 |
  | `remaining` | 队列中剩余未处理的区块数 |
  | `done`, `cancelled` | 是否完成 / 是否被取消 |
  | `lastError` | 最近一次错误信息（无则为 null） |

- `cancelJob(jobId)`：取消尚未完成的作业并清空剩余队列；未知或已完成返回 false。

```js
let job = ChunkJS.deleteChunksAsync("minecraft:overworld", xs, zs, 2)
ServerEvents.tick(event => {
    if (job < 0) return
    const st = ChunkJS.jobStatus(job)
    if (st.done) {
        console.info("删除完成: " + st.succeeded + "/" + st.total)
        job = -1
    }
})
```

## MCA 区域

一个 MCA 区域包含 32 x 32 个区块，对外是一个"区域文件集"：主文件 `r.<rx>.<rz>.mca` 以及可能存在的超大区块外部文件 `c.<cx>.<cz>.mcc`。区域操作要求目标区域完全卸载，区域内不能有玩家访问、强制加载区块或其他区块票据。

### ChunkJS.exportRegion(dimension, regionX, regionZ, destDir)

导出完整区域文件集（`.mca` + 属于该区域的外部 `.mcc`）。导出前会刷新原版区块 I/O 队列并创建目标目录。

```js
ChunkJS.exportRegion("minecraft:overworld", 0, 0, "regions/backup")
```

### ChunkJS.importRegion(dimension, sourcePath, regionX, regionZ)

导入完整区域文件集。sourcePath 指向 MCA 文件，例如：

```js
ChunkJS.importRegion(
  "minecraft:overworld",
  "regions/backup/r.0.0.mca",
  0,
  0
)
```

源文件名中的区域坐标必须与目标坐标一致。导入前会校验 MCA 体积与其中每个区块的 NBT，提交失败会把旧文件恢复回去。

带 force 参数的重载仍然保留兼容性，但区域导入始终刷新文件。

### 其他区域接口

```js
ChunkJS.deleteRegion("minecraft:overworld", 0, 0)
ChunkJS.deleteChunkRegion("minecraft:overworld", 32, 32)
ChunkJS.copyRegion("minecraft:overworld", "regions/backup/r.0.0.mca", 0, 0)
```

- `deleteRegion` 刷新并关闭区域文件句柄后，删除整个区域文件集（`.mca` + 外部 `.mcc`）。
- `copyRegion` 与 `importRegion` 一样要求源文件名坐标与目标一致，并校验源区域文件集后原子替换目标区域。

区域级替换不会强行卸载仍在使用的区域。调用返回 false 时查看服务端日志中的 ChunkJS 记录。

## 注意

- 执行破坏性操作前请备份世界。
- 区域导入和删除建议在没有玩家访问目标区域时执行。
- 大批量导入/删除请优先使用异步作业（`importChunksAsync` / `deleteChunksAsync`），每个区块的方块放置仍在服务端主线程执行。
- `unloadChunk` / `unloadRegion` 只是把区块交给原版卸载流程，区块可能还会被原版票据（玩家、强制加载、出生点）重新加载。
- 服务端日志中 ChunkJS 的详细信息已降到 DEBUG 级别；需要在 `log4j2.xml` 中把 `org.chunkjs` 调到 DEBUG 才能看到。
