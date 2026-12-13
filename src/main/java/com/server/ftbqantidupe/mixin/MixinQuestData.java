package com.server.ftbqantidupe.mixin;

import com.feed_the_beast.ftbquests.quest.QuestData; // 适配 1202.9.0.15：isRewardClaimed 声明在父类 QuestData 中
import com.feed_the_beast.ftbquests.quest.reward.Reward;
import com.feed_the_beast.ftbquests.util.ServerQuestData;
import com.server.ftbqantidupe.PlayerRewardNBTHelper;
import com.server.ftbqantidupe.network.PacketSyncUUIDRewards;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.UUID;

@Mixin(value = QuestData.class, remap = false)
public abstract class MixinQuestData {

    /**
     * 注入 1：检查奖励是否已领取（双端唯一入口）
     * isRewardClaimed 声明在父类 QuestData，客户端 ClientQuestData 未重写它，
     * 任务书 UI 的 isRewardClaimedSelf 最终也调用到这里，因此服务端与客户端状态都在本方法统一拦截：
     * 1. 客户端 UI 渲染上下文：QuestData 的子类仅有客户端 ClientQuestData 与服务端
     *    ServerQuestData 两个，非 ServerQuestData 即客户端 UI——先走 O(1) 整数缓存
     *    零分配查询，免去每帧 getTags 遍历 + String.format 的 GC 开销；
     *    未命中直接返回原版判定，不回退服务端 NBT（渲染线程跨线程读风险），
     *    缓存由同步包即时刷新。
     *    用 instanceof ServerQuestData 反向区分（而非 instanceof ClientQuestData），
     *    避免本通用 mixin（双端加载）的方法体字节码引用客户端专属类。
     * 2. 服务端上下文：在线玩家直接读 PlayerPersisted NBT 权威判定。
     */
    @Inject(method = "isRewardClaimed", at = @At("HEAD"), cancellable = true)
    private void onIsRewardClaimed(UUID playerId, Reward reward, CallbackInfoReturnable<Boolean> cir) {
        if (playerId == null || reward == null) {
            return;
        }
        if (reward.quest != null && reward.quest.canRepeat) {
            return; // 可重复领取的任务不做永久锁定
        }

        // 客户端 UI 渲染上下文（ClientQuestData）：只信同步缓存，未命中走原版判定后直接返回。
        // 不 fallthrough 到下方服务端 NBT 查询——单人/局域网时本方法在 UI 渲染线程调用，
        // 跨线程读取服务端玩家 NBT 与主线程领奖写入存在并发撕裂风险；
        // 缓存由领奖/登录/换队的同步包即时刷新（loopback 同 tick），无需回退查询
        if (!((Object) this instanceof ServerQuestData)) {
            if (PacketSyncUUIDRewards.isRewardIdClaimedClient(reward.id)) {
                cir.setReturnValue(true);
            }
            return;
        }

        // 服务端上下文：在线玩家直接读 PlayerPersisted NBT 权威判定
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server != null) {
            EntityPlayerMP player = server.getPlayerList().getPlayerByUUID(playerId);
            if (player != null && PlayerRewardNBTHelper.hasPlayerClaimed(player, reward)) {
                cir.setReturnValue(true);
            }
        }
    }
}