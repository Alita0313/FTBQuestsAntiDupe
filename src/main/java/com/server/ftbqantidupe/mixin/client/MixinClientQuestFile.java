package com.server.ftbqantidupe.mixin.client;

import com.feed_the_beast.ftbquests.client.ClientQuestFile;
import com.server.ftbqantidupe.network.PacketSyncUUIDRewards;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 客户端：任务书数据加载/热重载（/ftbquests reload 或重新同步）完成后，
 * Reward 对象全部重建，lockKey -> reward.id 的映射可能随之变化，
 * 标记整数缓存脏，下一帧渲染查询时自动重建（懒重建，无额外遍历开销）。
 */
@Mixin(value = ClientQuestFile.class, remap = false)
public abstract class MixinClientQuestFile {

    @Inject(method = "load", at = @At("RETURN"))
    private void onLoadFinished(CallbackInfo ci) {
        PacketSyncUUIDRewards.markCacheDirty();
    }
}