package com.server.ftbqantidupe.mixin;

import com.feed_the_beast.ftbquests.util.ServerQuestData; // 适配 1202.9.0.15：ServerQuestData 位于 util 包
import com.feed_the_beast.ftbquests.quest.reward.Reward;
import com.server.ftbqantidupe.PlayerRewardNBTHelper;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.Style;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ServerQuestData.class, remap = false)
public abstract class MixinServerQuestData {

    /**
     * 注入 2：执行领取奖励前拦截 + 领取后写入持久化 NBT
     * 同時覆盖单点领取和“一键领取全部奖励”的底层调用
     */
    @Inject(method = "claimReward", at = @At("HEAD"), cancellable = true)
    private void onClaimRewardHead(EntityPlayerMP player, Reward reward, boolean notify, CallbackInfo ci) {
        if (PlayerRewardNBTHelper.hasPlayerClaimed(player, reward)) {
            // 已领过的奖励静默取消发放；仅手动场景给出提示
            // （Auto-claim 的 NO_TOAST/INVISIBLE 路径 notify=false 天然静默）
            if (notify) {
                // 下发 translation key，由玩家客户端按自己的语言渲染
                // （本 mod 双端强制安装，客户端必有 lang 文件；颜色由 Style 携带，不再字符串拼接）
                ITextComponent msg = new TextComponentTranslation("ftbqantidupe.message.already_claimed");
                msg.setStyle(new Style().setColor(TextFormatting.RED));
                player.sendMessage(msg);
            }
            ci.cancel();
        }
    }

    @Inject(method = "claimReward", at = @At("RETURN"))
    private void onClaimRewardReturn(EntityPlayerMP player, Reward reward, boolean notify, CallbackInfo ci) {
        // 正常执行完原版发放逻辑后，立即将记录写入 playerdata
        PlayerRewardNBTHelper.markPlayerClaimed(player, reward);
    }
}
