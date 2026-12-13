package com.server.ftbqantidupe;

import com.feed_the_beast.ftbquests.quest.Chapter;
import com.feed_the_beast.ftbquests.quest.Quest;
import com.feed_the_beast.ftbquests.quest.QuestFile;
import com.feed_the_beast.ftbquests.quest.QuestObjectBase;
import com.feed_the_beast.ftbquests.quest.reward.Reward;
import com.feed_the_beast.ftbquests.quest.task.Task;
import com.feed_the_beast.ftblib.lib.data.ForgePlayer;
import com.feed_the_beast.ftblib.lib.data.Universe;
import com.server.ftbqantidupe.network.PacketSyncUUIDRewards;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.common.util.Constants;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 永久领取记录的持久化助手。
 *
 * 存储结构（PlayerPersisted NBT，紧凑化设计）：
 * - FTBQ_ClaimedIds     (TAG_INT_ARRAY)：已领奖励的 reward.id
 * - FTBQ_ClaimedTeamUids(TAG_INT_ARRAY)：领取时的 ForgeTeam UID（与 ClaimedIds 同序一一对应）
 * - FTBQ_ClaimedTimes   (TAG_INT_ARRAY)：领取时间 Unix 秒（与 ClaimedIds 同序；
 *   1.12.2 无 long 数组标签，秒级 int 足够）
 * - FTBQ_ClaimedTags    (TAG_LIST 内嵌 TAG_COMPOUND)：lock_ 自定义锁定标签条目
 *   {tag: String, team: int, time: long}
 *
 * 防刷模型：奖励领取按玩家账号永久锁定（跨队伍），任务进度遵循 FTBQuests 原生
 * 团队级存储——换队后任务从零开始，重新完成即可再次触发 onCompleted 与
 * 自动/手动领奖流程（个人已锁定的奖励由 MixinServerQuestData 拦截）。
 *
 * 领取时的队伍 UID 用于客户端 UI 区分"当前队伍期间领取"与"加入当前队伍之前
 * （换队前）领取"：tooltip 仅对后者显示特殊提示（见 MixinRewardTooltip）。
 */
public class PlayerRewardNBTHelper {

    private static final String PERSISTED_TAG = EntityPlayer.PERSISTED_NBT_TAG; // "PlayerPersisted"

    /** 已领奖励的 reward.id（int 数组，无自定义标签的普通奖励） */
    public static final String CLAIMED_IDS_KEY = "FTBQ_ClaimedIds";
    /** 领取时的队伍 UID（与 ClaimedIds 同序；-1 表示领取时无队伍上下文） */
    public static final String CLAIMED_TEAM_UIDS_KEY = "FTBQ_ClaimedTeamUids";
    /** 领取时间，Unix 秒（与 ClaimedIds 同序） */
    public static final String CLAIMED_TIMES_KEY = "FTBQ_ClaimedTimes";
    /** lock_ 自定义锁定标签：TAG_LIST 内嵌 TAG_COMPOUND {tag, team, time} */
    public static final String CLAIMED_TAGS_KEY = "FTBQ_ClaimedTags";

    /**
     * 提取奖励上配置的以 "lock_" 开头的固定锁定标签（如 lock_ae2_starter，
     * 防止后期修改任务导致 ID 漂移）；若无则返回 null，走 int[] 路径。
     * 适配 1202.9.0.15：tags 字段改为 QuestObjectBase#getTags() 方法
     */
    public static String getCustomLockTag(Reward reward) {
        if (reward != null && reward.getTags() != null) {
            for (String tag : reward.getTags()) {
                if (tag != null && tag.startsWith("lock_")) {
                    return tag;
                }
            }
        }
        return null;
    }

    /**
     * 检查玩家 playerdata 中是否已领取过该奖励（锁定判定与领取时机/队伍无关）
     */
    public static boolean hasPlayerClaimed(EntityPlayerMP player, Reward reward) {
        if (player == null || reward == null) {
            return false;
        }
        // 如果任务本身在编辑器中被设为“可重复领取”，则跳过永久锁定
        if (reward.quest != null && reward.quest.canRepeat) {
            return false;
        }

        NBTTagCompound persisted = getPersistedTag(player, false);
        if (persisted == null) {
            return false;
        }

        String customTag = getCustomLockTag(reward);
        if (customTag != null) {
            return containsTag(persisted, customTag);
        }
        return containsInt(persisted, CLAIMED_IDS_KEY, reward.id);
    }

    /**
     * 领取成功后，将锁定标记 + 领取元数据（队伍 UID / 时间）永久写入
     * playerdata/<UUID>.dat 的 PlayerPersisted 节点
     */
    public static void markPlayerClaimed(EntityPlayerMP player, Reward reward) {
        if (player == null || reward == null) {
            return;
        }
        if (reward.quest != null && reward.quest.canRepeat) {
            return;
        }

        NBTTagCompound persisted = getPersistedTag(player, true);

        // 记录领取时的队伍与时间：客户端 UI 据此区分“当前队伍期间领取”与“换队前领取”
        short teamUid = getCurrentTeamUid(player);
        long time = System.currentTimeMillis();

        String customTag = getCustomLockTag(reward);
        if (customTag != null) {
            addTagRecord(persisted, customTag, teamUid, time);
        } else {
            addClaimRecord(persisted, reward.id, teamUid, time / 1000L);
        }

        syncToClient(player); // 写入 NBT 后立即通知客户端更新 UI（打勾/提示行）
    }

    /**
     * 将玩家 PlayerPersisted 中的全部永久领取记录打包下发给客户端。
     * “换队前领取”的判定在服务端完成（领取时队伍 UID ≠ 玩家当前队伍 UID），
     * 客户端收到的 prevIds 即最终结果，不依赖任务书同步时序。
     * 时间仅在服务端 NBT 记录，网络层不传。
     */
    public static void syncToClient(EntityPlayerMP player) {
        if (player == null) {
            return;
        }

        int[] claimedIds = new int[0];
        int[] claimedTeamUids = new int[0];
        int[] prevIds = new int[0];
        List<PacketSyncUUIDRewards.TagRecord> claimedTags = Collections.emptyList();

        NBTTagCompound persisted = getPersistedTag(player, false);
        if (persisted != null) {
            if (persisted.hasKey(CLAIMED_IDS_KEY, Constants.NBT.TAG_INT_ARRAY)) {
                claimedIds = persisted.getIntArray(CLAIMED_IDS_KEY);
                claimedTeamUids = persisted.hasKey(CLAIMED_TEAM_UIDS_KEY, Constants.NBT.TAG_INT_ARRAY)
                        ? persisted.getIntArray(CLAIMED_TEAM_UIDS_KEY) : new int[claimedIds.length];

                short curTeamUid = getCurrentTeamUid(player);
                IntSet prevSet = new IntOpenHashSet();
                for (int i = 0; i < claimedIds.length; i++) {
                    int claimTeam = i < claimedTeamUids.length ? claimedTeamUids[i] : -1;
                    if (claimTeam != curTeamUid) {
                        prevSet.add(claimedIds[i]);
                    }
                }
                prevIds = prevSet.toIntArray();
            }
            if (persisted.hasKey(CLAIMED_TAGS_KEY, Constants.NBT.TAG_LIST)) {
                NBTTagList list = persisted.getTagList(CLAIMED_TAGS_KEY, Constants.NBT.TAG_COMPOUND);
                if (list.tagCount() > 0) {
                    short curTeamUid = getCurrentTeamUid(player);
                    claimedTags = new ArrayList<>(list.tagCount());
                    for (int i = 0; i < list.tagCount(); i++) {
                        NBTTagCompound entry = list.getCompoundTagAt(i);
                        int tagTeam = entry.hasKey("team") ? entry.getInteger("team") : -1;
                        claimedTags.add(new PacketSyncUUIDRewards.TagRecord(
                                entry.getString("tag"), tagTeam, tagTeam != curTeamUid));
                    }
                }
            }
        }
        PacketSyncUUIDRewards.INSTANCE.sendTo(
                new PacketSyncUUIDRewards(claimedIds, prevIds, claimedTags), player);
    }

    /**
     * 官方重置进度联动清理：从玩家 PlayerPersisted 中移除指定节点对应的锁定记录。
     * 支持 Reward（单个奖励）、Task（等同其所属任务）、Quest（含全部奖励）、
     * Chapter（含全部任务）、QuestFile（整本任务书）；
     * withDependencies 时连同依赖任务一并清理（对应 RESET_DEPS）。
     * 先在内存集合中批量收集要移除的 id/tag，再一次性过滤写回（ids 与其元数据
     * 两个平行数组同步过滤保持同序），避免逐条扩容数组。
     */
    public static void clearNodeLocks(EntityPlayerMP player, QuestObjectBase node, boolean withDependencies) {
        NBTTagCompound persisted = getPersistedTag(player, false);
        if (persisted == null || node == null) {
            return;
        }

        IntSet idsToRemove = new IntOpenHashSet();
        Set<String> tagsToRemove = new HashSet<>();
        collectNodesToClear(node, withDependencies, Collections.newSetFromMap(new IdentityHashMap<>()),
                idsToRemove, tagsToRemove);

        if (!idsToRemove.isEmpty() && persisted.hasKey(CLAIMED_IDS_KEY, Constants.NBT.TAG_INT_ARRAY)) {
            int[] ids = persisted.getIntArray(CLAIMED_IDS_KEY);
            int[] teamUids = persisted.hasKey(CLAIMED_TEAM_UIDS_KEY, Constants.NBT.TAG_INT_ARRAY)
                    ? persisted.getIntArray(CLAIMED_TEAM_UIDS_KEY) : new int[ids.length];
            int[] times = persisted.hasKey(CLAIMED_TIMES_KEY, Constants.NBT.TAG_INT_ARRAY)
                    ? persisted.getIntArray(CLAIMED_TIMES_KEY) : new int[ids.length];

            int[] newIds = new int[ids.length];
            int[] newTeamUids = new int[ids.length];
            int[] newTimes = new int[ids.length];
            int count = 0;
            for (int i = 0; i < ids.length; i++) {
                if (!idsToRemove.contains(ids[i])) {
                    newIds[count] = ids[i];
                    // 元数据缺失（早期版本数据）时以 -1/0 占位，保持与 ids 同序
                    newTeamUids[count] = i < teamUids.length ? teamUids[i] : -1;
                    newTimes[count] = i < times.length ? times[i] : 0;
                    count++;
                }
            }
            persisted.setIntArray(CLAIMED_IDS_KEY, Arrays.copyOf(newIds, count));
            persisted.setIntArray(CLAIMED_TEAM_UIDS_KEY, Arrays.copyOf(newTeamUids, count));
            persisted.setIntArray(CLAIMED_TIMES_KEY, Arrays.copyOf(newTimes, count));
        }

        if (!tagsToRemove.isEmpty() && persisted.hasKey(CLAIMED_TAGS_KEY, Constants.NBT.TAG_LIST)) {
            NBTTagList oldList = persisted.getTagList(CLAIMED_TAGS_KEY, Constants.NBT.TAG_COMPOUND);
            NBTTagList newList = new NBTTagList();
            for (int i = 0; i < oldList.tagCount(); i++) {
                NBTTagCompound entry = oldList.getCompoundTagAt(i);
                if (!tagsToRemove.contains(entry.getString("tag"))) {
                    newList.appendTag(entry);
                }
            }
            persisted.setTag(CLAIMED_TAGS_KEY, newList);
        }
    }

    // ================= 内部工具方法 =================

    private static void collectNodesToClear(QuestObjectBase node, boolean withDependencies, Set<Object> seen,
                                            IntSet idsToRemove, Set<String> tagsToRemove) {
        if (node == null || !seen.add(node)) {
            return;
        }

        if (node instanceof Task) {
            // 单个任务被重置：等同其所属任务被重置，重置后奖励可重新领取
            collectNodesToClear(((Task) node).quest, withDependencies, seen, idsToRemove, tagsToRemove);
        } else if (node instanceof Reward) {
            Reward r = (Reward) node;
            String customTag = getCustomLockTag(r);
            if (customTag != null) {
                tagsToRemove.add(customTag);
            } else {
                idsToRemove.add(r.id);
            }
        } else if (node instanceof Quest) {
            Quest q = (Quest) node;
            for (Reward r : q.rewards) {
                collectNodesToClear(r, false, seen, idsToRemove, tagsToRemove);
            }
            if (withDependencies) {
                for (QuestObjectBase dep : q.dependencies) {
                    collectNodesToClear(dep, true, seen, idsToRemove, tagsToRemove);
                }
            }
        } else if (node instanceof Chapter) {
            for (Quest q : ((Chapter) node).quests) {
                collectNodesToClear(q, withDependencies, seen, idsToRemove, tagsToRemove);
            }
        } else if (node instanceof QuestFile) {
            for (Chapter c : ((QuestFile) node).chapters) {
                collectNodesToClear(c, withDependencies, seen, idsToRemove, tagsToRemove);
            }
        }
    }

    /**
     * 玩家当前所在队伍的 UID（个人队伍也视为队伍）；无队伍上下文返回 -1
     */
    private static short getCurrentTeamUid(EntityPlayerMP player) {
        ForgePlayer forgePlayer = Universe.get().getPlayer(player.getUniqueID());
        if (forgePlayer != null && forgePlayer.hasTeam() && forgePlayer.team != null) {
            return forgePlayer.team.getUID();
        }
        return -1;
    }

    /**
     * 追加一条领取记录：ids / teamUids / times 三个平行数组同序追加（已存在则忽略）
     */
    private static void addClaimRecord(NBTTagCompound persisted, int id, short teamUid, long timeSec) {
        int[] ids = persisted.hasKey(CLAIMED_IDS_KEY, Constants.NBT.TAG_INT_ARRAY)
                ? persisted.getIntArray(CLAIMED_IDS_KEY) : new int[0];
        int[] teamUids = persisted.hasKey(CLAIMED_TEAM_UIDS_KEY, Constants.NBT.TAG_INT_ARRAY)
                ? persisted.getIntArray(CLAIMED_TEAM_UIDS_KEY) : new int[ids.length];
        int[] times = persisted.hasKey(CLAIMED_TIMES_KEY, Constants.NBT.TAG_INT_ARRAY)
                ? persisted.getIntArray(CLAIMED_TIMES_KEY) : new int[ids.length];

        for (int v : ids) {
            if (v == id) {
                return; // 去重：正常流程不应重复领取
            }
        }
        persisted.setIntArray(CLAIMED_IDS_KEY, appendInt(ids, id));
        persisted.setIntArray(CLAIMED_TEAM_UIDS_KEY, appendInt(pad(teamUids, ids.length, -1), teamUid));
        persisted.setIntArray(CLAIMED_TIMES_KEY, appendInt(pad(times, ids.length, 0), (int) timeSec));
    }

    /**
     * 追加一条 lock_ 标签记录：TAG_LIST 内嵌 TAG_COMPOUND {tag, team, time}（已存在则忽略）
     */
    private static void addTagRecord(NBTTagCompound persisted, String tag, short teamUid, long time) {
        NBTTagList list = persisted.hasKey(CLAIMED_TAGS_KEY, Constants.NBT.TAG_LIST)
                ? persisted.getTagList(CLAIMED_TAGS_KEY, Constants.NBT.TAG_COMPOUND)
                : new NBTTagList();
        for (int i = 0; i < list.tagCount(); i++) {
            if (tag.equals(list.getCompoundTagAt(i).getString("tag"))) {
                return;
            }
        }
        NBTTagCompound entry = new NBTTagCompound();
        entry.setString("tag", tag);
        entry.setInteger("team", teamUid);
        entry.setLong("time", time);
        list.appendTag(entry);
        persisted.setTag(CLAIMED_TAGS_KEY, list);
    }

    /**
     * lock_ 标签是否已记录
     */
    private static boolean containsTag(NBTTagCompound persisted, String tag) {
        if (!persisted.hasKey(CLAIMED_TAGS_KEY, Constants.NBT.TAG_LIST)) {
            return false;
        }
        NBTTagList list = persisted.getTagList(CLAIMED_TAGS_KEY, Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < list.tagCount(); i++) {
            if (tag.equals(list.getCompoundTagAt(i).getString("tag"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 读取 PlayerPersisted 节点；createIfMissing 时才创建缺失的中间节点
     */
    private static NBTTagCompound getPersistedTag(EntityPlayerMP player, boolean createIfMissing) {
        if (player == null) {
            return null;
        }
        NBTTagCompound entityData = player.getEntityData();
        if (!entityData.hasKey(PERSISTED_TAG, Constants.NBT.TAG_COMPOUND)) {
            if (!createIfMissing) {
                return null;
            }
            entityData.setTag(PERSISTED_TAG, new NBTTagCompound());
        }
        return entityData.getCompoundTag(PERSISTED_TAG);
    }

    /**
     * 补齐旧数据缺失的元数据数组到目标长度（占位值填充），保持与 ids 同序
     */
    private static int[] pad(int[] src, int targetLen, int placeholder) {
        if (src.length == targetLen) {
            return src;
        }
        int[] out = new int[targetLen];
        for (int i = 0; i < targetLen; i++) {
            out[i] = i < src.length ? src[i] : placeholder;
        }
        return out;
    }

    private static int[] appendInt(int[] src, int value) {
        int[] out = Arrays.copyOf(src, src.length + 1);
        out[src.length] = value;
        return out;
    }

    private static boolean containsInt(NBTTagCompound persisted, String key, int value) {
        if (!persisted.hasKey(key, Constants.NBT.TAG_INT_ARRAY)) {
            return false;
        }
        for (int v : persisted.getIntArray(key)) {
            if (v == value) {
                return true;
            }
        }
        return false;
    }
}