# FTBQAntiDupe — FTB Quests 跨团队刷奖励防护

适用于 **Minecraft 1.12.2 + Forge 14.23.5.2864 + FTB Quests 1202.9.0.15** 的反刷补丁模组（服务端与客户端都需安装，经 MixinBooter 加载 Mixin）。

## 解决什么问题

FTB Quests 的任务进度与奖励领取状态**绑定在团队（Team）上**。玩家可以：

1. 在 A 队领取任务奖励；
2. 退出 A 队、新建/加入 B 队——此时 B 队的任务数据是一片空白；
3. 重新做一遍任务，**再次领取同一份奖励**。

本模组把"已领取"永久绑定到**玩家账号**而非团队：无论怎么换队、建队，同一账号对同一奖励一生只能领一次。任务进度遵循 FTB Quests 原生团队模型——换队后任务从零开始，重新完成即可正常触发任务完成流程；但已锁定的奖励不会重复发放。

## 玩家可见的效果

- 领取奖励后，该奖励永久锁定到账号；任务书里该奖励显示**已领取状态**（打勾）
- **换队前领取的**奖励，鼠标悬停时会追加红色提示：`✖ 你之前已经领取过该奖励了！`（物品奖励会完整保留标题、品质颜色、Lore；当前队伍期间领取的不提示）
- 强行尝试领取已锁定奖励时聊天栏提示：`此任务奖励已绑定当前账号，无法重复领取！`
- 可重复领取（canRepeat）的任务不受任何影响

## 管理员指令

```
/ftbqclear <玩家名>             清空该玩家全部永久领奖记录
/ftbqclear <玩家名> <lockKey>   只解除单个奖励锁定
```

- 权限等级 2（OP）；支持 `@p` 等选择器
- 清除后立即向该玩家客户端发送同步包，**无需重进游戏**任务书即刷新
- `<lockKey>` 支持 Tab 补全（列出该玩家实际已锁定的键），格式为奖励的 `lock_` 自定义标签或 `%08X` 十六进制 reward.id
- 官方 `/ftbquests change_progress` 重置进度时，对应奖励的锁定记录会**自动联动清除**，无需手动清理

## 安装要求

| 组件 | 版本 | 位置 |
|---|---|---|
| Minecraft | 1.12.2 | — |
| Forge | 14.23.5.2864 | — |
| MixinBooter | 11.8+ | **服务端和客户端**都要装 |
| FTB Quests | 1202.9.0.15（含 FTBLib 5.4.7.2 前置） | **服务端和客户端**都要装 |

服务器环境说明：面向 CatServer/Mohist 混合端设计（此类端会加载 Locale，模组消息统一走 `TextComponentTranslation` 由客户端按玩家语言渲染）。

## 技术实现

- 5 个 Mixin（经 MixinBooter 晚加载）：
  - `MixinServerQuestData` — `claimReward` 收口拦截（全部领取入口的总闸）
  - `MixinQuestData` — `isRewardClaimed` 判定接管（双端，UI 打勾状态）
  - `MixinMessageClaimAllRewards` — "一键领取全部"循环层预检过滤
  - `MixinQuestObjectBase` — 官方重置进度联动清锁
  - `MixinClientQuestFile` / `MixinRewardTooltip` — 客户端 tooltip 与热重载刷新
- 存储：玩家 NBT `PlayerPersisted` 节点下 `FTBQ_ClaimedIds`（int 数组）+ 领取时队伍 UID + 领取时间（三个平行数组）+ `FTBQ_ClaimedTags`（lock_ 自定义标签，compound 列表）——相比字符串键值对，存档体积缩小约 90%，死亡重生深拷贝近乎零开销
- 同步：登录/换队/领奖后二进制协议全量下发（id 数组 + 换队前领取子集 + 标签条目），客户端以 fastutil `IntSet` 承载每帧 O(1) 零分配查询
- 安全性：网络包读取带数量上限防御；Netty 线程（断线事件）与主线程的缓存操作严格分离

## 构建

```bash
./gradlew build
```

产物位于 `build/libs/FTBQAntiDupe-<版本>.jar`。编译依赖全部使用 `libs/` 目录的本地 jar（与服务端实际版本严格一致），不依赖远程 maven。

## 版本历史

| 版本 | 要点 |
|---|---|
| 1.2.4 | tooltip 物品信息逐行染色还原原版渲染（标题品质色/属性行灰色） |
| 1.2.3 | 物品奖励 tooltip 补全标题与 Lore（修复提示行顶掉商品信息） |
| 1.2.1 | 移除诊断日志 |
| 1.2.0 | "换队前领取"判定移到服务端；修复 tooltip/锁定状态不同步 |
| 1.1.x | 领取记录带队伍 UID 与时间戳；紧凑 int[] 存储；二进制同步协议；指令/文案完善 |
| 1.0.x | 初始版本：UUID 领奖锁定 + 换队进度继承（该功能已在 1.2.0 移除） |
