package com.server.ftbqantidupe.network;

import com.feed_the_beast.ftbquests.client.ClientQuestFile;
import com.feed_the_beast.ftbquests.quest.Chapter;
import com.feed_the_beast.ftbquests.quest.Quest;
import com.feed_the_beast.ftbquests.quest.reward.Reward;
import com.server.ftbqantidupe.PlayerRewardNBTHelper;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端 -> 客户端 的永久领取记录同步包（二进制紧凑协议）
 *
 * 每条领取记录带元数据（领取时队伍 UID / 时间），客户端据此区分
 * “当前队伍期间领取”与“加入当前队伍之前（换队前）领取”：
 * - CLIENT_CLAIMED_IDS：全部已领 id，供 MixinQuestData UI 判定（打勾）
 * - CLIENT_PREV_TEAM_IDS：仅换队前领取的 id，供 MixinRewardTooltip 提示行
 * tags（lock_ 标签）映射到 reward.id 需任务书加载完成，由 rebuild 补映射。
 */
public class PacketSyncUUIDRewards implements IMessage {

    public static final SimpleNetworkWrapper INSTANCE = NetworkRegistry.INSTANCE.newSimpleChannel("ftbqantidupe");

    /** 全量已领 id（仅客户端主线程访问） */
    private static final IntSet CLIENT_CLAIMED_IDS = new IntOpenHashSet();

    /** 换队前领取的 id 子集（仅客户端主线程访问） */
    private static final IntSet CLIENT_PREV_TEAM_IDS = new IntOpenHashSet();

    /** lock_ 标签原始条目（并发集：断线/连接事件在 Netty 线程清空） */
    private static final Set<TagRecord> CLIENT_CLAIMED_TAGS = Collections.newSetFromMap(new ConcurrentHashMap<>());

    /** 收包原始数据（volatile——Netty 线程断线时置空，IntSet 留给主线程 rebuild 时清） */
    private static volatile int[] lastSyncedIds = new int[0];
    private static volatile int[] lastSyncedPrev = new int[0];

    /** 缓存脏标记：volatile——断线/连接/热重载置位，主线程懒重建 */
    private static volatile boolean idCacheDirty = true;

    /** lock_ 标签条目：标签 + 领取时队伍 UID + 是否换队前领取（服务端判定） */
    public static class TagRecord {
        public final String tag;
        public final int teamUid;
        public final boolean prev;

        public TagRecord(String tag, int teamUid, boolean prev) {
            this.tag = tag;
            this.teamUid = teamUid;
            this.prev = prev;
        }
    }

    private int[] claimedIds;
    private int[] prevIds;
    private List<TagRecord> claimedTags;

    public PacketSyncUUIDRewards() {
        this.claimedIds = new int[0];
        this.prevIds = new int[0];
        this.claimedTags = new ArrayList<>();
    }

    public PacketSyncUUIDRewards(int[] claimedIds, int[] prevIds, List<TagRecord> claimedTags) {
        this.claimedIds = claimedIds == null ? new int[0] : claimedIds;
        this.prevIds = prevIds == null ? new int[0] : prevIds;
        this.claimedTags = claimedTags == null ? Collections.<TagRecord>emptyList() : claimedTags;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        // 防御性校验：count 声明不得超过剩余字节承载上限（id 每条 4 字节，tag 每条下限 7 字节），
        // 恶意/损坏包声明超大 count 会撑爆接收端内存；不合法则整包数据丢弃
        int idCount = buf.readInt();
        if (idCount < 0 || (long) idCount * 4L > buf.readableBytes()) {
            this.claimedIds = new int[0];
            this.prevIds = new int[0];
            this.claimedTags = new ArrayList<>();
            return;
        }
        this.claimedIds = new int[idCount];
        for (int i = 0; i < idCount; i++) {
            this.claimedIds[i] = buf.readInt();
        }
        int prevCount = buf.readInt();
        if (prevCount < 0 || (long) prevCount * 4L > buf.readableBytes()) {
            this.claimedIds = new int[0];
            this.prevIds = new int[0];
            this.claimedTags = new ArrayList<>();
            return;
        }
        this.prevIds = new int[prevCount];
        for (int i = 0; prevCount > 0 && i < prevCount; i++) {
            this.prevIds[i] = buf.readInt();
        }
        int tagCount = buf.readInt();
        if (tagCount < 0 || (long) tagCount * 7L > buf.readableBytes()) {
            this.claimedTags = new ArrayList<>();
            return;
        }
        this.claimedTags = new ArrayList<>(tagCount);
        for (int i = 0; i < tagCount; i++) {
            this.claimedTags.add(new TagRecord(
                    ByteBufUtils.readUTF8String(buf),
                    buf.readInt(),
                    buf.readBoolean()));
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(claimedIds.length);
        for (int id : claimedIds) {
            buf.writeInt(id);
        }
        buf.writeInt(prevIds.length);
        for (int prev : prevIds) {
            buf.writeInt(prev);
        }
        buf.writeInt(claimedTags.size());
        for (TagRecord r : claimedTags) {
            ByteBufUtils.writeUTF8String(buf, r.tag);
            buf.writeInt(r.teamUid);
            buf.writeBoolean(r.prev);
        }
    }

    /**
     * 任务书 UI 每帧渲染的 O(1) 零分配查询：该奖励是否已领取（任意时机，UI 打勾用）。
     * 缓存标脏时先重建；任务书尚未同步完成（INSTANCE 为 null）时保持脏标记，
     * 查询返回 false，待加载完成后由下一次渲染查询自然触发重建。
     */
    public static boolean isRewardIdClaimedClient(int rewardId) {
        if (idCacheDirty) {
            rebuildClientCache();
        }
        return CLIENT_CLAIMED_IDS.contains(rewardId);
    }

    /**
     * 该奖励是否为“加入当前队伍之前（换队前）领取”——仅供 tooltip 提示行使用
     */
    public static boolean isRewardClaimedInPreviousTeam(int rewardId) {
        if (idCacheDirty) {
            rebuildClientCache();
        }
        return CLIENT_PREV_TEAM_IDS.contains(rewardId);
    }

    /** 任务书热重载后标脏（MixinClientQuestFile 调用） */
    public static void markCacheDirty() {
        idCacheDirty = true;
    }

    /**
     * 清空客户端缓存（断线/连接事件调用，运行于 Netty 线程）。
     * 本线程只做安全的 volatile 写与并发集清空；两个 IntSet（主线程独占）
     * 通过 addScheduledTask 排到主线程显式清空——Minecraft 主线程调度器
     * 不依赖连接存在，断线后依然可用。rebuild 开头的无条件 clear 作为第二道保险。
     */
    public static void clearClientCache() {
        lastSyncedIds = new int[0];
        lastSyncedPrev = new int[0];
        CLIENT_CLAIMED_TAGS.clear();
        Minecraft.getMinecraft().addScheduledTask(() -> {
            CLIENT_CLAIMED_IDS.clear();
            CLIENT_PREV_TEAM_IDS.clear();
            idCacheDirty = true;
        });
    }

    /**
     * 全量重建渲染查询集：
     * - CLIENT_CLAIMED_IDS：全部已领 id（含 tags 映射命中的）
     * - CLIENT_PREV_TEAM_IDS：换队前领取的 id（服务端已判定好，直接灌入）
     * 仅在客户端主线程调用（渲染查询懒触发 / 收包任务内主动调用）。
     * 开头的无条件 clear 兼任断线后的残留清理（clearClientCache 的第二道保险）。
     */
    private static void rebuildClientCache() {
        int[] ids = lastSyncedIds;
        int[] prev = lastSyncedPrev;

        CLIENT_CLAIMED_IDS.clear();
        CLIENT_CLAIMED_IDS.addAll(IntArrayList.wrap(ids));

        CLIENT_PREV_TEAM_IDS.clear();
        CLIENT_PREV_TEAM_IDS.addAll(IntArrayList.wrap(prev));

        // 任务书尚未从服务端同步完成：保持脏标记，等加载好后由下一次查询触发补映射
        if (ClientQuestFile.INSTANCE == null) {
            return;
        }

        if (!CLIENT_CLAIMED_TAGS.isEmpty()) {
            for (Chapter chapter : ClientQuestFile.INSTANCE.chapters) {
                for (Quest quest : chapter.quests) {
                    if (quest.canRepeat) {
                        continue; // 可重复任务无永久锁定记录
                    }
                    for (Reward reward : quest.rewards) {
                        String rewardTag = PlayerRewardNBTHelper.getCustomLockTag(reward);
                        TagRecord hit = null;
                        if (rewardTag != null) {
                            for (TagRecord r : CLIENT_CLAIMED_TAGS) {
                                if (r.tag.equals(rewardTag)) {
                                    hit = r;
                                    break;
                                }
                            }
                        }
                        if (hit != null) {
                            CLIENT_CLAIMED_IDS.add(reward.id);
                            if (hit.prev) {
                                CLIENT_PREV_TEAM_IDS.add(reward.id);
                            }
                        }
                    }
                }
            }
        }
        idCacheDirty = false;
    }

    public static class Handler implements IMessageHandler<PacketSyncUUIDRewards, IMessage> {
        @Override
        public IMessage onMessage(PacketSyncUUIDRewards message, MessageContext ctx) {
            Minecraft.getMinecraft().addScheduledTask(() -> {
                lastSyncedIds = message.claimedIds;
                lastSyncedPrev = message.prevIds;
                CLIENT_CLAIMED_TAGS.clear();
                CLIENT_CLAIMED_TAGS.addAll(message.claimedTags);
                rebuildClientCache();
            });
            return null;
        }
    }
}
