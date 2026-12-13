package com.server.ftbqantidupe;

import com.feed_the_beast.ftblib.events.team.ForgeTeamCreatedEvent;
import com.feed_the_beast.ftblib.events.team.ForgeTeamPlayerJoinedEvent;
import com.feed_the_beast.ftblib.events.team.ForgeTeamPlayerLeftEvent;
import com.server.ftbqantidupe.command.CommandFTBQClear;
import com.server.ftbqantidupe.network.PacketSyncUUIDRewards;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.relauncher.Side;
import zone.rong.mixinbooter.ILateMixinLoader;

import java.util.Collections;
import java.util.List;

@Mod(
        modid = FTBQAntiDupeMod.MODID,
        name = FTBQAntiDupeMod.NAME,
        version = FTBQAntiDupeMod.VERSION,
        dependencies = "required-after:mixinbooter;required-after:ftbquests"
        // 注意：自定义网络同步包要求客户端也安装本 mod，
        // 因此不声明 acceptableRemoteVersions = "*"
)
public class FTBQAntiDupeMod implements ILateMixinLoader {

    public static final String MODID = "ftbqantidupe";
    public static final String NAME = "FTB Quests PlayerPersisted Anti-Dupe";
    public static final String VERSION = "1.2.4";

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        // 注册网络同步数据包
        PacketSyncUUIDRewards.INSTANCE.registerMessage(PacketSyncUUIDRewards.Handler.class, PacketSyncUUIDRewards.class, 0, Side.CLIENT);
        MinecraftForge.EVENT_BUS.register(this);
    }

    // 1. 玩家登录服务器时：下发持久化领奖记录，刷新任务书 UI 状态
    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.player instanceof EntityPlayerMP) {
            PlayerRewardNBTHelper.syncToClient((EntityPlayerMP) event.player);
        }
    }

    // 2. 进队/退队/建队时：队伍上下文变化（显示的领奖状态随之变化），同步刷新客户端缓存。
    //    任务进度遵循 FTBQuests 原生团队级存储：换队后从零开始，重新完成任务即再次触发
    //    onCompleted 与领奖流程（已锁定的奖励由 MixinServerQuestData 按账号拦截）
    @SubscribeEvent
    public void onTeamJoined(ForgeTeamPlayerJoinedEvent event) {
        if (event.getPlayer().isOnline()) {
            PlayerRewardNBTHelper.syncToClient(event.getPlayer().getPlayer());
        }
    }

    @SubscribeEvent
    public void onTeamLeft(ForgeTeamPlayerLeftEvent event) {
        if (event.getPlayer().isOnline()) {
            PlayerRewardNBTHelper.syncToClient(event.getPlayer().getPlayer());
        }
    }

    @SubscribeEvent
    public void onTeamCreated(ForgeTeamCreatedEvent event) {
        if (event.getTeam().getOwner() != null && event.getTeam().getOwner().isOnline()) {
            PlayerRewardNBTHelper.syncToClient(event.getTeam().getOwner().getPlayer());
        }
    }

    // 服务端启动时注册管理员调试指令 /ftbqclear
    @Mod.EventHandler
    public void onServerStarting(FMLServerStartingEvent event) {
        event.registerServerCommand(new CommandFTBQClear());
    }

    @Override
    public List<String> getMixinConfigs() {
        return Collections.singletonList("mixins.ftbqantidupe.json");
    }
}