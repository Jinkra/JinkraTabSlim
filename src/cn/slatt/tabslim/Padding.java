package cn.slatt.tabslim;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.proxy.protocol.packet.RemovePlayerInfoPacket;
import com.velocitypowered.proxy.protocol.packet.UpsertPlayerInfoPacket;
import com.velocitypowered.proxy.protocol.packet.UpsertPlayerInfoPacket.Action;
import com.velocitypowered.proxy.protocol.packet.chat.ComponentHolder;
import io.netty.channel.ChannelHandlerContext;
import net.kyori.adventure.text.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 满 15 人就分两栏。分几栏由客户端决定，超过 20 个名字才分，所以在末尾补空格子凑到 21 个。
 * 空格子只存在于各人的客户端里，代理和子服都不知道，不占名额，也不影响在线人数。
 */
final class Padding {
    private static final int FROM = 15, FILL_TO = 21, WAIT_MS = 200;
    private static final UUID[] IDS = new UUID[FILL_TO - FROM];
    static {
        for (int i = 0; i < IDS.length; i++) IDS[i] = new UUID(0x534C4154_54004000L, 0x8000000000000000L + i);
    }

    private final ProtocolVersion version;
    /** 客户端列表里看得见的人，不含空格子。隐藏的（比如 NPC）不算 */
    private final Set<UUID> listed = new HashSet<>();
    private int shown;
    private boolean waiting;

    Padding(ProtocolVersion version) { this.version = version; }

    /** 进入新世界。1.20.2 起客户端这时的列表是全新的；更早的版本会留着，由代理逐个移除 */
    void reset() {
        if (version.lessThan(ProtocolVersion.MINECRAFT_1_20_2)) return;
        listed.clear();
        shown = 0;
    }

    void onInfo(ChannelHandlerContext ctx, UpsertPlayerInfoPacket p) {
        if (!p.containsAction(Action.UPDATE_LISTED)) return;
        for (UpsertPlayerInfoPacket.Entry e : p.getEntries()) {
            if (e.isListed()) listed.add(e.getProfileId()); else listed.remove(e.getProfileId());
        }
        later(ctx);
    }

    void onRemove(ChannelHandlerContext ctx, RemovePlayerInfoPacket p) {
        listed.removeAll(new HashSet<>(p.getProfilesToRemove()));
        adjust(ctx); // 马上补，和退出的更新一起到，否则会闪一下一栏
    }

    private int wanted() { return listed.size() >= FROM && listed.size() < FILL_TO ? FILL_TO - listed.size() : 0; }

    /** 稍等再调整：进服时名单是分几次到的，免得中途来回变。万一出错，waiting 停在 true，就不再调整 */
    private void later(ChannelHandlerContext ctx) {
        if (waiting || wanted() == shown) return;
        waiting = true;
        ctx.executor().schedule(() -> { adjust(ctx); waiting = false; }, WAIT_MS, TimeUnit.MILLISECONDS);
    }

    private void adjust(ChannelHandlerContext ctx) {
        int want = wanted();
        if (want == shown || ctx.isRemoved()) return;
        if (want < shown) {
            ctx.writeAndFlush(new RemovePlayerInfoPacket(List.of(IDS).subList(want, shown)));
        } else {
            EnumSet<Action> actions = EnumSet.of(Action.ADD_PLAYER, Action.UPDATE_GAME_MODE, Action.UPDATE_LISTED, Action.UPDATE_LATENCY, Action.UPDATE_DISPLAY_NAME);
            if (version.noLessThan(ProtocolVersion.MINECRAFT_1_21_2)) actions.add(Action.UPDATE_LIST_ORDER);
            List<UpsertPlayerInfoPacket.Entry> add = new ArrayList<>();
            for (int i = shown; i < want; i++) {
                UpsertPlayerInfoPacket.Entry e = new UpsertPlayerInfoPacket.Entry(IDS[i]);
                e.setProfile(new GameProfile(IDS[i], "", List.of()));
                e.setGameMode(3); // 旁观：排在所有人后面，而且客户端不画 Ping 数字
                e.setListed(true);
                e.setLatency(0);
                e.setDisplayName(new ComponentHolder(version, Component.empty()));
                e.setListOrder(-1);
                add.add(e);
            }
            ctx.writeAndFlush(new UpsertPlayerInfoPacket(actions, add));
        }
        shown = want;
    }
}
