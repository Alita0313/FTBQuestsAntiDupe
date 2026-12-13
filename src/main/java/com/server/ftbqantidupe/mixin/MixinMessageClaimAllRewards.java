package com.server.ftbqantidupe.mixin;

import com.feed_the_beast.ftbquests.net.MessageClaimAllRewards;
import com.feed_the_beast.ftbquests.quest.reward.Reward;
import com.feed_the_beast.ftbquests.util.ServerQuestData; // 适配 1202.9.0.15：ServerQuestData 位于 util 包
import net.minecraft.entity.player.EntityPlayerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 注入 4：一键领取全部奖励（MessageClaimAllRewards#onMessage）循环层预检过滤。
 *
 * 原版循环（1202.9.0.15 字节码核实）对已完成任务的每个奖励只检查
 * getExcludeFromClaimAll 后即以 notify=true 调 claimReward，无 isRewardClaimed 预检——
 * 换队后的玩家对大量历史已个人锁定的奖励会成批触发拦截红字轰炸。
 * 本重定向把 MixinQuestData 接管过的 isRewardClaimed（原版队伍记录 + PlayerPersisted
 * 个人锁）作为循环预检：已领奖励在进入 claimReward 之前静默跳过，
 * 与原版对“队伍已领”奖励的静默行为一致；未领奖励照常发放。
 */
@Mixin(value = MessageClaimAllRewards.class, remap = false)
public abstract class MixinMessageClaimAllRewards {

    @Redirect(
            method = "onMessage(Lnet/minecraft/entity/player/EntityPlayerMP;)V",
            at = @At(
                    value = "INVOKE",
                    // target 须用 util 包（quest 包无此类）；调用不在 Lambda 中，onMessage 方法体内直接 INVOKE
                    target = "Lcom/feed_the_beast/ftbquests/util/ServerQuestData;claimReward(Lnet/minecraft/entity/player/EntityPlayerMP;Lcom/feed_the_beast/ftbquests/quest/reward/Reward;Z)V"
            )
    )
    private void redirectClaimRewardInLoop(ServerQuestData data, EntityPlayerMP player, Reward reward, boolean notify) {
        if (data.isRewardClaimed(player.getUniqueID(), reward)) {
            return; // 个人锁/队伍记录已命中：循环层静默跳过，不进 claimReward
        }
        data.claimReward(player, reward, notify);
    }
}