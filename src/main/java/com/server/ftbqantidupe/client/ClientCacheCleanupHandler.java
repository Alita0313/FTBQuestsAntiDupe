package com.server.ftbqantidupe.client;

import com.server.ftbqantidupe.FTBQAntiDupeMod;
import com.server.ftbqantidupe.network.PacketSyncUUIDRewards;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import net.minecraftforge.fml.relauncher.Side;

/**
 * 客户端本地缓存（CLIENT_CLAIMED_IDS / CLIENT_CLAIMED_TAGS）的生命周期守卫。
 *
 * 为什么必须在断开/连接时清空：
 * 1. 断开服务器 A 后打开单人存档——单人世界（集成服务端）同样运行本 mod，
 *    PlayerLoggedInEvent 会重发单人存档数据覆盖缓存（Handler 本身就是 clear+addAll），
 *    此场景多数能自愈；但若切向的是未安装本 mod 的服务器 B，B 不会发任何同步包，
 *    A 的领奖锁会永久残留，B 的任务书 isRewardClaimed / 奖励 tooltip 会误判“已领取”。
 * 2. ClientConnectedToServerEvent（handshake 完成时）清空，覆盖“连接 B 完成 ~
 *    同步包到达”窗口期的误锁。
 *
 * 总线注意（1.12.2 实测 forge 源码 NetworkDispatcher 245/487/502 行）：
 * ClientDisconnectionFromServerEvent / ClientConnectedToServerEvent 均直接
 * post 到 MinecraftForge.EVENT_BUS；@Mod.EventBusSubscriber 也注册到同一总线
 * 并按 Side 过滤，专用服务端不加载本类。
 */
@Mod.EventBusSubscriber(modid = FTBQAntiDupeMod.MODID, value = Side.CLIENT)
public class ClientCacheCleanupHandler {

    @SubscribeEvent
    public static void onClientDisconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        PacketSyncUUIDRewards.clearClientCache();
    }

    @SubscribeEvent
    public static void onClientConnected(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        PacketSyncUUIDRewards.clearClientCache();
    }
}