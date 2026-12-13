package com.server.ftbqantidupe.command;

import com.server.ftbqantidupe.PlayerRewardNBTHelper;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.Style;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.common.util.Constants;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 管理员调试指令：
 * /ftbqclear <玩家名>            清空该玩家全部永久领奖记录
 * /ftbqclear <玩家名> <lockKey>  仅清除指定锁定键（Tab 可自动补全已锁定的 Key）；
 *                               lockKey 为奖励的 lock_ 自定义标签或 %08X 十六进制 reward.id
 * 清除后立即向该玩家客户端发送同步包，无需重进游戏即可刷新任务书 UI
 *
 * 翻译说明：服务器为 CatServer/Mohist 混合端，其会加载 Locale（mod lang 在服务端可用），
 * 全部消息统一走 TextComponentTranslation，无需服务端预翻译。
 */
public class CommandFTBQClear extends CommandBase {

    private static final String PERSISTED_TAG = EntityPlayer.PERSISTED_NBT_TAG; // "PlayerPersisted"

    /** 简易构造：带颜色的翻译消息（translation key + 格式化参数由 Locale 渲染） */
    private static ITextComponent tr(TextFormatting color, String key, Object... args) {
        ITextComponent msg = new TextComponentTranslation(key, args);
        msg.setStyle(new Style().setColor(color));
        return msg;
    }

    @Override
    public String getName() {
        return "ftbqclear";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        // getUsage 只能返回 String（1.12.2 无 ITextComponent 版本），
        // 借 TextComponentTranslation 服务端翻译后取纯文本
        return new TextComponentTranslation("ftbqantidupe.command.ftbqclear.usage").getUnformattedText();
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2; // 仅 OP 管理员（权限等级 2 及以上）可执行
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length < 1 || args.length > 2) {
            throw new WrongUsageException(getUsage(sender));
        }

        // 获取目标在线玩家（支持选择器 @p 等）
        EntityPlayerMP targetPlayer = getPlayer(server, sender, args[0]);
        NBTTagCompound entityData = targetPlayer.getEntityData();

        if (!entityData.hasKey(PERSISTED_TAG, Constants.NBT.TAG_COMPOUND)) {
            sender.sendMessage(tr(TextFormatting.YELLOW, "ftbqantidupe.command.no_records", targetPlayer.getName()));
            return;
        }

        NBTTagCompound persisted = entityData.getCompoundTag(PERSISTED_TAG);
        boolean hasIds = persisted.hasKey(PlayerRewardNBTHelper.CLAIMED_IDS_KEY, Constants.NBT.TAG_INT_ARRAY);
        boolean hasTags = persisted.hasKey(PlayerRewardNBTHelper.CLAIMED_TAGS_KEY, Constants.NBT.TAG_LIST);
        if (!hasIds && !hasTags) {
            sender.sendMessage(tr(TextFormatting.YELLOW, "ftbqantidupe.command.no_records", targetPlayer.getName()));
            return;
        }

        // 模式 1：只传了 <玩家名>，清空该玩家全部领奖锁定记录
        if (args.length == 1) {
            int count = (hasIds ? persisted.getIntArray(PlayerRewardNBTHelper.CLAIMED_IDS_KEY).length : 0)
                    + (hasTags ? persisted.getTagList(PlayerRewardNBTHelper.CLAIMED_TAGS_KEY, Constants.NBT.TAG_STRING).tagCount() : 0);
            persisted.removeTag(PlayerRewardNBTHelper.CLAIMED_IDS_KEY);
            persisted.removeTag(PlayerRewardNBTHelper.CLAIMED_TAGS_KEY);
            // 立即向客户端同步，刷新任务书 UI
            PlayerRewardNBTHelper.syncToClient(targetPlayer);

            sender.sendMessage(tr(TextFormatting.GREEN, "ftbqantidupe.command.cleared_all", targetPlayer.getName(), count));
            return;
        }

        // 模式 2：传入了具体的 <lockKey>，仅清除指定条目的锁定
        String targetKey = args[1];
        if (targetKey.startsWith("lock_")) {
            // lock_ 自定义标签：从字符串列表中移除
            if (!hasTags || !removeTagFromList(persisted, targetKey)) {
                sender.sendMessage(tr(TextFormatting.RED, "ftbqantidupe.command.key_not_found", targetKey));
                return;
            }
        } else {
            // 十六进制 reward.id：从 int 数组中移除
            int targetId;
            try {
                targetId = (int) Long.parseLong(targetKey, 16);
            } catch (NumberFormatException e) {
                sender.sendMessage(tr(TextFormatting.RED, "ftbqantidupe.command.key_not_found", targetKey));
                return;
            }
            int[] ids = hasIds ? persisted.getIntArray(PlayerRewardNBTHelper.CLAIMED_IDS_KEY) : new int[0];
            int[] filtered = filterIntValue(ids, targetId);
            if (filtered.length == ids.length) {
                sender.sendMessage(tr(TextFormatting.RED, "ftbqantidupe.command.key_not_found", targetKey));
                return;
            }
            persisted.setIntArray(PlayerRewardNBTHelper.CLAIMED_IDS_KEY, filtered);
        }
        // 立即向客户端同步，刷新任务书 UI
        PlayerRewardNBTHelper.syncToClient(targetPlayer);

        // 主体绿色文字 + 追加青色 key 兄弟组件
        // （targetKey 是用户数据而非翻译 key，必须用 TextComponentString 原样显示，
        //   包成 TextComponentTranslation 会被当 key 查找，含 % 时还可能触发 format 解析异常）
        sender.sendMessage(tr(TextFormatting.GREEN, "ftbqantidupe.command.cleared_key", targetPlayer.getName())
                .appendSibling(new TextComponentString(targetKey)
                        .setStyle(new Style().setColor(TextFormatting.AQUA))));
    }

    /**
     * 支持管理员在聊天框按 Tab 键自动补全：
     * - 第 1 个参数：补全在线玩家名
     * - 第 2 个参数：自动读取目标玩家 NBT 中实际已锁定的所有 lockKey（十六进制 id + lock_ 标签）供选择！
     */
    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, @Nullable BlockPos targetPos) {
        if (args.length == 1) {
            return getListOfStringsMatchingLastWord(args, server.getOnlinePlayerNames());
        } else if (args.length == 2) {
            EntityPlayerMP targetPlayer = server.getPlayerList().getPlayerByUsername(args[0]);
            if (targetPlayer != null) {
                NBTTagCompound entityData = targetPlayer.getEntityData();
                if (entityData.hasKey(PERSISTED_TAG, Constants.NBT.TAG_COMPOUND)) {
                    NBTTagCompound persisted = entityData.getCompoundTag(PERSISTED_TAG);
                    List<String> lockedKeys = new ArrayList<>();
                    if (persisted.hasKey(PlayerRewardNBTHelper.CLAIMED_IDS_KEY, Constants.NBT.TAG_INT_ARRAY)) {
                        for (int id : persisted.getIntArray(PlayerRewardNBTHelper.CLAIMED_IDS_KEY)) {
                            lockedKeys.add(String.format("%08X", id));
                        }
                    }
                    if (persisted.hasKey(PlayerRewardNBTHelper.CLAIMED_TAGS_KEY, Constants.NBT.TAG_LIST)) {
                        NBTTagList tags = persisted.getTagList(PlayerRewardNBTHelper.CLAIMED_TAGS_KEY, Constants.NBT.TAG_COMPOUND);
                        for (int i = 0; i < tags.tagCount(); i++) {
                            lockedKeys.add(tags.getCompoundTagAt(i).getString("tag"));
                        }
                    }
                    if (!lockedKeys.isEmpty()) {
                        return getListOfStringsMatchingLastWord(args, lockedKeys);
                    }
                }
            }
        }
        return Collections.emptyList();
    }

    /**
     * 从 CLAIMED_TAGS 的 compound 条目列表中移除指定标签并写回；未命中返回 false
     */
    private static boolean removeTagFromList(NBTTagCompound persisted, String target) {
        NBTTagList oldList = persisted.getTagList(PlayerRewardNBTHelper.CLAIMED_TAGS_KEY, Constants.NBT.TAG_COMPOUND);
        NBTTagList newList = new NBTTagList();
        boolean removed = false;
        for (int i = 0; i < oldList.tagCount(); i++) {
            NBTTagCompound entry = oldList.getCompoundTagAt(i);
            if (!removed && target.equals(entry.getString("tag"))) {
                removed = true;
                continue;
            }
            newList.appendTag(entry);
        }
        if (!removed) {
            return false;
        }
        persisted.setTag(PlayerRewardNBTHelper.CLAIMED_TAGS_KEY, newList);
        return true;
    }

    /**
     * 过滤掉单个 int 值；未命中时返回原数组引用
     */
    private static int[] filterIntValue(int[] src, int value) {
        int foundAt = -1;
        for (int i = 0; i < src.length; i++) {
            if (src[i] == value) {
                foundAt = i;
                break;
            }
        }
        if (foundAt < 0) {
            return src;
        }
        int[] out = new int[src.length - 1];
        int idx = 0;
        for (int v : src) {
            if (v != value) {
                out[idx++] = v;
            }
        }
        return out;
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return index == 0;
    }
}