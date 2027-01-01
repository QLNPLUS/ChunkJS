# ChunkJS

**ChunkJS** is a small server-side addon for **KubeJS** that exposes Minecraft's chunk and MCA region file operations to your scripts. It registers a single global object `ChunkJS` in server scripts, so you can delete, export, import and copy chunks or whole 32×32 regions at runtime — without leaving the game.

Everything runs on the logical server; no client installation is needed.

## Features

| Operations | Functions |
|---|---|
| Chunks | `deleteChunk`, `exportChunk`, `importChunk`, `importChunks`, `clearDroppedItems` |
| Regions (32×32 chunks) | `exportRegion`, `importRegion`, `copyRegion`, `deleteRegion`, `deleteChunkRegion` |

- **Chunk import** loads the target chunk, clears it, places the source blocks through the vanilla `setBlock` pipeline (so block entities, block states and updates behave like vanilla), restores block entity NBT and writes the result back to disk.
- **Region operations** treat a region as one file set: `r.<rx>.<rz>.mca` plus any external oversized chunk files `c.<cx>.<cz>.mcc`. Imports and copies validate the file (size + every chunk's NBT), stage the files, swap them atomically and roll back on failure.
- Relative paths are resolved against `<server>/config/chunkjs/`; absolute paths are also accepted.
- Every function returns `true` / `false`, with detailed logging under the `ChunkJS` logger.

## Requirements

- Minecraft **1.20.1** + **Forge** 47.x + **KubeJS** 2001.x
- Minecraft **1.21.1** + **NeoForge** 21.1.x + **KubeJS** 2101.x
- Server-side only. Single-player works too (integrated server).

## KubeJS examples

Place these in `kubejs/server_scripts/`.

### Backup and restore a chunk

```js
// server_scripts/chunkjs_chunk.js

// Export the chunk at (10, -5) in the overworld to config/chunkjs/backup/chunk_10_-5.nbt
const saved = ChunkJS.exportChunk('minecraft:overworld', 10, -5, 'backup/chunk_10_-5.nbt')
console.info(`ChunkJS export: ${saved}`)

// Import it back later (replaces the chunk's blocks, block entities and disk data)
const restored = ChunkJS.importChunk('minecraft:overworld', 10, -5, 'backup/chunk_10_-5.nbt')
console.info(`ChunkJS import: ${restored}`)

// Delete a chunk so it regenerates from the seed the next time it is loaded
ChunkJS.deleteChunk('minecraft:overworld', 10, -5)

// Remove all dropped items in a chunk
ChunkJS.clearDroppedItems('minecraft:overworld', 10, -5)
```

### Bulk import several chunks

```js
// Three arrays must have the same length; returns true only if every chunk succeeded
ChunkJS.importChunks(
  'minecraft:overworld',
  ['backup/a.nbt', 'backup/b.nbt', 'backup/c.nbt'],
  [10, 11, 12],
  [-5, -5, -5]
)
```

### Region backup / restore (32×32 chunks)

```js
// Export region (0, 0): r.0.0.mca + any c.*.mcc into config/chunkjs/regions/backup/
ChunkJS.exportRegion('minecraft:overworld', 0, 0, 'regions/backup')

// Copy it back (source file name must match the target region coordinates)
ChunkJS.copyRegion('minecraft:overworld', 'regions/backup/r.0.0.mca', 0, 0)

// Import from another directory
ChunkJS.importRegion('minecraft:overworld', 'regions/backup/r.0.0.mca', 0, 0)

// Delete the whole region file set
ChunkJS.deleteRegion('minecraft:overworld', 0, 0)

// Same as deleteChunkRegion, but by chunk coordinates: region = (chunkX >> 5, chunkZ >> 5)
ChunkJS.deleteChunkRegion('minecraft:overworld', 32, 32)
```

### A command to wipe a chunk

```js
// server_scripts/chunkjs_command.js
ServerEvents.commandRegistry(event => {
  const { commands: Commands, arguments: Arguments } = event

  event.register(
    Commands.literal('chunkwipe')
      .requires(src => src.hasPermission(2))
      .then(Commands.argument('x', Arguments.INTEGER.create(event))
        .then(Commands.argument('z', Arguments.INTEGER.create(event))
          .executes(ctx => {
            const x = Arguments.INTEGER.getResult(ctx, 'x')
            const z = Arguments.INTEGER.getResult(ctx, 'z')
            const ok = ChunkJS.deleteChunk('minecraft:overworld', x, z)
            ctx.source.player?.tell(`ChunkJS deleteChunk(${x}, ${z}) -> ${ok}`)
            return ok ? 1 : 0
          })))
  )
})
```

## Important notes

- **Back up your world** before any destructive operation.
- Region operations require the target region to be **fully unloaded** — no players inside, no force-load tickets, no chunk-loading machines. If the region is still loaded the call returns `false` and logs why.
- `importRegion` and `copyRegion` require the source file's name to match the target region (`r.0.0.mca` → region 0,0) because chunk data inside a raw MCA cannot be relocated.
- `deleteRegion` removes the whole region file set (`.mca` + external `.mcc`), so no orphaned oversized chunks are left behind.
- Large imports place blocks on the server thread; split huge jobs into several batches.
- A complete API reference (in Chinese) is in the repository: `API.md`.

## Links

- Source code & issue tracker: https://github.com/QLNPLUS/ChunkJS

---

# ChunkJS（中文）

**ChunkJS** 是一个 **KubeJS** 服务端附属模组，把 Minecraft 的区块与 MCA 区域文件操作暴露给脚本：在服务端脚本里可以直接调用全局对象 `ChunkJS`，在游戏运行时删除、导出、导入、复制单个区块或整个 32×32 区域，无需退出服务器。

所有逻辑都在逻辑服务端执行，客户端不需要安装。

## 功能

| 操作 | 函数 |
|---|---|
| 区块 | `deleteChunk`、`exportChunk`、`importChunk`、`importChunks`、`clearDroppedItems` |
| 区域（32×32 区块） | `exportRegion`、`importRegion`、`copyRegion`、`deleteRegion`、`deleteChunkRegion` |

- **区块导入**：加载目标区块 → 清空 → 用原版 `setBlock` 管道放置源方块并恢复方块实体 NBT → 写回磁盘，行为与原版管道一致。
- **区域操作**把一个区域当作文件集处理：`r.<rx>.<rz>.mca` 加上可能存在的超大区块外部文件 `c.<cx>.<cz>.mcc`。导入/复制会先校验（文件体积 + 每个区块的 NBT），再分阶段写入、原子替换，失败回滚。
- 相对路径以 `<服务端>/config/chunkjs/` 为根目录，也可以使用绝对路径。
- 所有函数返回 `true` / `false`，详细日志在 `ChunkJS` 日志记录器下。

## 前置

- Minecraft **1.20.1** + **Forge** 47.x + **KubeJS** 2001.x
- Minecraft **1.21.1** + **NeoForge** 21.1.x + **KubeJS** 2101.x
- 仅服务端；单人游戏（内置服务端）同样可用。

## KubeJS 示例

放在 `kubejs/server_scripts/` 下即可。

### 备份并还原一个区块

```js
// server_scripts/chunkjs_chunk.js

// 把主世界 (10, -5) 的区块导出到 config/chunkjs/backup/chunk_10_-5.nbt
const saved = ChunkJS.exportChunk('minecraft:overworld', 10, -5, 'backup/chunk_10_-5.nbt')
console.info(`ChunkJS 导出：${saved}`)

// 之后再导回来（替换方块、方块实体与磁盘数据）
const restored = ChunkJS.importChunk('minecraft:overworld', 10, -5, 'backup/chunk_10_-5.nbt')
console.info(`ChunkJS 导入：${restored}`)

// 删除区块：下次加载时按种子重新生成地形
ChunkJS.deleteChunk('minecraft:overworld', 10, -5)

// 清理区块内的掉落物实体
ChunkJS.clearDroppedItems('minecraft:overworld', 10, -5)
```

### 批量导入区块

```js
// 三个数组长度必须一致；全部成功才返回 true
ChunkJS.importChunks(
  'minecraft:overworld',
  ['backup/a.nbt', 'backup/b.nbt', 'backup/c.nbt'],
  [10, 11, 12],
  [-5, -5, -5]
)
```

### 区域备份 / 还原（32×32 区块）

```js
// 导出区域 (0, 0)：r.0.0.mca 和外部 c.*.mcc 一起复制到 config/chunkjs/regions/backup/
ChunkJS.exportRegion('minecraft:overworld', 0, 0, 'regions/backup')

// 复制回去（源文件名必须与目标区域坐标一致）
ChunkJS.copyRegion('minecraft:overworld', 'regions/backup/r.0.0.mca', 0, 0)

// 从别的目录导入
ChunkJS.importRegion('minecraft:overworld', 'regions/backup/r.0.0.mca', 0, 0)

// 删除整个区域文件集
ChunkJS.deleteRegion('minecraft:overworld', 0, 0)

// 按区块坐标删除区域：区域 = (chunkX >> 5, chunkZ >> 5)
ChunkJS.deleteChunkRegion('minecraft:overworld', 32, 32)
```

### 注册一条清空区块的指令

```js
// server_scripts/chunkjs_command.js
ServerEvents.commandRegistry(event => {
  const { commands: Commands, arguments: Arguments } = event

  event.register(
    Commands.literal('chunkwipe')
      .requires(src => src.hasPermission(2))
      .then(Commands.argument('x', Arguments.INTEGER.create(event))
        .then(Commands.argument('z', Arguments.INTEGER.create(event))
          .executes(ctx => {
            const x = Arguments.INTEGER.getResult(ctx, 'x')
            const z = Arguments.INTEGER.getResult(ctx, 'z')
            const ok = ChunkJS.deleteChunk('minecraft:overworld', x, z)
            ctx.source.player?.tell(`ChunkJS deleteChunk(${x}, ${z}) -> ${ok}`)
            return ok ? 1 : 0
          })))
  )
})
```

## 注意事项

- 执行破坏性操作前请**备份世界**。
- 区域操作要求目标区域**完全卸载**（区域内无玩家、无强制加载票据、无区块加载机器），否则返回 `false` 并在日志中说明原因。
- `importRegion` / `copyRegion` 要求源文件名坐标与目标一致（`r.0.0.mca` → 区域 0,0），因为原始 MCA 内的区块坐标无法整体搬移。
- `deleteRegion` 会删除整个区域文件集（`.mca` + 外部 `.mcc`），不会留下孤立的超大区块文件。
- 大批量导入会在服务端主线程放置方块，建议分批执行。
- 完整 API 参考见仓库里的 `API.md`。

## 链接

- 源码与问题反馈：https://github.com/QLNPLUS/ChunkJS
