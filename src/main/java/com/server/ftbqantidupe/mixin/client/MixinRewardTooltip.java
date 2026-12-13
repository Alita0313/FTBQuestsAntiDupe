package com.server.ftbqantidupe.mixin.client;

import com.feed_the_beast.ftbquests.quest.reward.ItemReward;
import com.feed_the_beast.ftbquests.quest.reward.Reward;
import com.server.ftbqantidupe.network.PacketSyncUUIDRewards;
import net.minecraft.client.Minecraft;
import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.item.ItemStack;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.text.TextFormatting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 客户端：奖励图标悬停提示（Tooltip）
 * 鼠标放在任务书奖励上时，若该奖励是加入当前队伍之前（换队前）领取的，
 * 追加醒目提示行；当前队伍期间领取的不提示。
 * 依赖 PacketSyncUUIDRewards 的换队前领取集合（isRewardClaimedInPreviousTeam），
 * 渲染帧 O(1) 零分配查询。
 *
 * ItemReward 特别处理：ItemReward#addMouseOverText 是空实现，FTBLib 依赖
 * “list 为空则走原版物品 renderToolTip”的约定展示标题/Lore——我们一旦塞入
 * 内容就会让 FTBLib 跳过原版渲染，只剩提示行。因此 ItemReward 且 list 为空时，
 * 先把物品完整 tooltip（含稀有度颜色）补进 list 再追加提示行。
 */
@Mixin(value = Reward.class, remap = false)
public abstract class MixinRewardTooltip {

    @Inject(method = "addMouseOverText", at = @At("RETURN"))
    private void onAddMouseOverText(List<String> list, CallbackInfo ci) {
        Reward self = (Reward) (Object) this;
        if (self.quest != null && self.quest.canRepeat) {
            return; // 可重复领取的任务不做永久锁定
        }

        if (PacketSyncUUIDRewards.isRewardClaimedInPreviousTeam(self.id)) {
            // 物品奖励且 list 为空（原版本打算走 renderToolTip 分支）：先补全商品信息
            if (self instanceof ItemReward && list.isEmpty()) {
                ItemStack stack = ((ItemReward) self).item;
                if (stack != null && !stack.isEmpty()) {
                    Minecraft mc = Minecraft.getMinecraft();
                    ITooltipFlag flag = mc.gameSettings.advancedItemTooltips
                            ? ITooltipFlag.TooltipFlags.ADVANCED
                            : ITooltipFlag.TooltipFlags.NORMAL;
                    List<String> itemTooltip = stack.getTooltip(mc.player, flag);
                    // 逐行染色，还原原版 GuiScreen#renderToolTip 的预处理
                    // （GuiScreen.getItemToolTip 字节码：标题行上 Forge 稀有度颜色，
                    //   其余行统一灰色前缀——行内自带颜色代码的附魔紫/属性蓝会覆盖灰色不受影响）
                    for (int i = 0; i < itemTooltip.size(); ++i) {
                        if (i == 0) {
                            itemTooltip.set(i, stack.getItem().getForgeRarity(stack).getColor() + itemTooltip.get(i));
                        } else {
                            itemTooltip.set(i, TextFormatting.GRAY + itemTooltip.get(i));
                        }
                    }
                    list.addAll(itemTooltip);
                }
            }
            list.add(TextFormatting.RED + I18n.format("ftbqantidupe.tooltip.already_claimed_line1"));
        }
    }
}