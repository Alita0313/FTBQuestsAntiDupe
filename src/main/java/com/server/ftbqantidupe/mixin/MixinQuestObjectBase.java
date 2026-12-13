package com.server.ftbqantidupe.mixin;

import com.feed_the_beast.ftblib.lib.data.ForgePlayer;
import com.feed_the_beast.ftbquests.quest.ChangeProgress;
import com.feed_the_beast.ftbquests.quest.QuestData;
import com.feed_the_beast.ftbquests.quest.QuestObjectBase;
import com.feed_the_beast.ftbquests.util.ServerQuestData;
import com.server.ftbqantidupe.PlayerRewardNBTHelper;
import net.minecraft.entity.player.EntityPlayerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 官方"重置进度"联动清理：
 * /ftbquests change_progress 指令与任务书编辑器的右键重置，底层都走
 * QuestObjectBase#forceProgress(QuestData, ChangeProgress, boolean)（changeProgress
 * 在基类是空方法且被所有子类重写，forceProgress 才是公共入口）。
 * 检测到 RESET / RESET_DEPS 时，同步删除该团队在线成员 PlayerPersisted 中
 * 对应节点的锁定 NBT 并刷新客户端 UI，避免"官方已重置、Mixin 又锁回"。
 */
@Mixin(value = QuestObjectBase.class, remap = false)
public abstract class MixinQuestObjectBase {

    @Inject(method = "forceProgress", at = @At("HEAD"))
    private void onForceProgress(QuestData data, ChangeProgress type, boolean notifyPlayers, CallbackInfo ci) {
        if (!type.reset) { // 仅 RESET / RESET_DEPS
            return;
        }
        if (!(data instanceof ServerQuestData)) {
            return;
        }

        ServerQuestData serverData = (ServerQuestData) data;
        QuestObjectBase self = (QuestObjectBase) (Object) this;

        // 遍历该团队所有在线成员（离线成员无法触碰实体 NBT，可用 /ftbqclear 单独清理）
        for (ForgePlayer forgePlayer : serverData.team.getMembers()) {
            if (forgePlayer != null && forgePlayer.isOnline()) {
                EntityPlayerMP player = forgePlayer.getPlayer();
                PlayerRewardNBTHelper.clearNodeLocks(player, self, type.dependencies);
                PlayerRewardNBTHelper.syncToClient(player); // 实时刷新客户端打勾与悬浮提示
            }
        }
    }
}
