# ChunkJS API v1.4.0

ChunkJS 为 KubeJS 服务端脚本提供区块和 MCA 区域文件操作。所有函数返回布尔值。

相对路径以 <服务端>/config/chunkjs/ 为根目录；也可以使用绝对路径。

## 区块

```js
ChunkJS.deleteChunk("minecraft:overworld", 10, -5)
ChunkJS.exportChunk("minecraft:overworld", 10, -5, "backup/chunk.nbt")
ChunkJS.importChunk("minecraft:overworld", 10, -5, "backup/chunk.nbt")
ChunkJS.clearDroppedItems("minecraft:overworld", 10, -5)
```

importChunks(dimension, paths[], chunkXs[], chunkZs[]) 用于批量导入。三个数组必须长度一致，所有区块都成功处理时才返回 true。

## MCA 区域

一个 MCA 区域包含 32 x 32 个区块。区域操作要求目标区域完全卸载，区域内不能有玩家访问、强制加载区块或其他区块票据。

### ChunkJS.exportRegion(dimension, regionX, regionZ, destDir)

导出完整区域文件集，包括 r.<rx>.<rz>.mca 和外部大区块文件 c.<cx>.<cz>.mcc。导出前会刷新原版区块 I/O 队列，并创建目标目录。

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

源文件名中的区域坐标必须与目标坐标一致。导入前会校验 MCA 和其中的区块 NBT，提交失败会恢复目标区域。

带 force 参数的重载仍然保留兼容性，但现在区域导入始终刷新文件。

### 其他区域接口

```js
ChunkJS.deleteRegion("minecraft:overworld", 0, 0)
ChunkJS.deleteChunkRegion("minecraft:overworld", 32, 32)
ChunkJS.copyRegion("minecraft:overworld", "regions/backup/r.0.0.mca", 0, 0)
```

区域级替换不会强行卸载仍在使用的区域。调用返回 false 时查看服务端日志中的 ChunkJS 记录。

## 注意

- 执行破坏性操作前请备份世界。
- 区域导入和删除建议在没有玩家访问目标区域时执行。
- 大批量导入会在服务端主线程放置大量方块，建议分批执行。
