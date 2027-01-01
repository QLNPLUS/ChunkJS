# ChunkJS API v1.5.0

ChunkJS 为 KubeJS 服务端脚本提供区块和 MCA 区域文件操作。所有函数返回布尔值。

相对路径以 `<服务端>/config/chunkjs/` 为根目录；也可以使用绝对路径。

## 区块

```js
ChunkJS.deleteChunk("minecraft:overworld", 10, -5)
ChunkJS.exportChunk("minecraft:overworld", 10, -5, "backup/chunk.nbt")
ChunkJS.importChunk("minecraft:overworld", 10, -5, "backup/chunk.nbt")
ChunkJS.clearDroppedItems("minecraft:overworld", 10, -5)
```

- `deleteChunk` 清空区块在 MCA 中的记录；如果区块当前已加载，会同时清空内存里的方块，客户端立即可见。区块下次重新加载时会重新生成地形。
- `exportChunk` 优先从内存序列化已加载区块，未加载区块则从磁盘读取。输出为压缩 NBT。
- `importChunk` 加载目标区块，清空后用原版 `setBlock` 管道放置源区块的方块和方块实体，随后写回磁盘。`force`、`mode` 参数仅为兼容旧脚本保留，实际行为一致。
- `clearDroppedItems` 移除区块范围内的掉落物实体，适合在 `deleteChunk` / `importChunk` 之后调用。

`importChunks(dimension, paths[], chunkXs[], chunkZs[])` 用于批量导入。三个数组必须长度一致，所有区块都成功处理时才返回 true。
每个区块先完成清空、放置方块与方块实体 NBT、写盘；所有区块处理完后再统一发送方块实体数据包。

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
- 大批量导入会在服务端主线程放置大量方块，建议分批执行。
- 服务端日志中 ChunkJS 的详细信息已降到 DEBUG 级别；需要在 `log4j2.xml` 中把 `org.chunkjs` 调到 DEBUG 才能看到。
