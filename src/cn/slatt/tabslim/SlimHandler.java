package cn.slatt.tabslim;

import com.velocitypowered.api.TextHolder;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.data.StringCollection;
import com.velocitypowered.proxy.protocol.packet.HeaderAndFooterPacket;
import com.velocitypowered.proxy.protocol.packet.JoinGamePacket;
import com.velocitypowered.proxy.protocol.packet.RemovePlayerInfoPacket;
import com.velocitypowered.proxy.protocol.packet.UpsertPlayerInfoPacket;
import com.velocitypowered.proxy.protocol.packet.scoreboard.TeamPacket;
import com.velocitypowered.proxy.scoreboard.TeamProperties;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** 每个玩家的连接一个，只在该连接自己的网络线程里运行，所以不用加锁 */
final class SlimHandler extends ChannelOutboundHandlerAdapter {
    private static final EnumSet<UpsertPlayerInfoPacket.Action> NAME_ONLY = EnumSet.of(UpsertPlayerInfoPacket.Action.UPDATE_DISPLAY_NAME);
    private static final int NAME_WAIT_MS = 15, HEADER_GAP_MS = 90;

    private final ProtocolVersion version;
    private final Predicate<String> animated;
    private final Logger logger;
    private boolean warned;
    private Padding padding; // 为空就不补空格子

    private final Map<UUID, UpsertPlayerInfoPacket.Entry> names = new LinkedHashMap<>();
    private HeaderAndFooterPacket header;
    private long headerAt = System.nanoTime() - 1_000_000_000L;

    /** 原队伍名 → 队伍里的玩家；这些队伍在客户端那边都并进了 shared */
    private final Map<String, List<String>> folded = new HashMap<>();
    /** 没合并的队伍 → 队伍里的玩家：玩家刚进服时 TAB 还不知道他是哪个组的，等认出来了再并进去 */
    private final Map<String, List<String>> plain = new HashMap<>();
    private String shared;
    private byte[] look;
    private List<Object> rules;

    SlimHandler(ProtocolVersion version, Predicate<String> animated, boolean pad, Logger logger) {
        this.padding = pad ? new Padding(version) : null;
        this.version = version;
        this.animated = animated;
        this.logger = logger;
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        boolean taken = false;
        try {
            taken = switch (msg) {
                case UpsertPlayerInfoPacket p -> onInfo(ctx, p);
                case HeaderAndFooterPacket p -> onHeader(ctx, p);
                case TeamPacket p -> onTeam(ctx, p);
                case RemovePlayerInfoPacket p -> { flushNames(ctx); yield false; }
                case JoinGamePacket p -> { reset(); yield false; }
                default -> false;
            };
        } catch (Throwable e) {
            if (!warned) logger.warn("合并 TAB 更新时出错，这一条照原样发送（之后的错误不再提示）", e);
            warned = true;
        }
        if (!taken) ctx.write(msg, promise);
        else if (!promise.isVoid()) promise.trySuccess();
        if (padding != null) pad(ctx, msg);
    }

    /** 放在原来的内容发出去之后；万一出错就不再补，不影响别的 */
    private void pad(ChannelHandlerContext ctx, Object msg) {
        try {
            switch (msg) {
                case UpsertPlayerInfoPacket p -> padding.onInfo(ctx, p);
                case RemovePlayerInfoPacket p -> padding.onRemove(ctx, p);
                case JoinGamePacket p -> padding.reset();
                default -> { }
            }
        } catch (Throwable e) {
            padding = null;
            logger.warn("补空格子时出错，这个玩家不再分栏", e);
        }
    }

    /** 客户端进入新世界时会清空队伍 */
    private void reset() {
        folded.clear();
        plain.clear();
        shared = null;
    }

    // ---- TAB 列表里的称号：同一刻的更新合成一个包 ----

    private boolean onInfo(ChannelHandlerContext ctx, UpsertPlayerInfoPacket p) {
        if (!p.getActions().equals(NAME_ONLY)) {
            flushNames(ctx); // 其他更新（比如有人进服）不能抢到前面
            return false;
        }
        if (names.isEmpty()) ctx.executor().schedule(() -> { flushNames(ctx); ctx.flush(); }, NAME_WAIT_MS, TimeUnit.MILLISECONDS);
        for (UpsertPlayerInfoPacket.Entry e : p.getEntries()) names.put(e.getProfileId(), e);
        return true;
    }

    private void flushNames(ChannelHandlerContext ctx) {
        if (names.isEmpty()) return;
        ctx.write(new UpsertPlayerInfoPacket(EnumSet.copyOf(NAME_ONLY), new ArrayList<>(names.values())));
        names.clear();
    }

    // ---- 顶部和底部：挨得太近的两次只发后一次 ----

    private boolean onHeader(ChannelHandlerContext ctx, HeaderAndFooterPacket p) {
        long gap = (System.nanoTime() - headerAt) / 1_000_000;
        if (header == null && gap >= HEADER_GAP_MS) {
            headerAt = System.nanoTime();
            return false;
        }
        if (header == null) ctx.executor().schedule(() -> {
            HeaderAndFooterPacket latest = header;
            header = null;
            headerAt = System.nanoTime();
            ctx.writeAndFlush(latest);
        }, HEADER_GAP_MS - gap, TimeUnit.MILLISECONDS);
        header = p;
        return true;
    }

    // ---- 头顶名牌：同组的人并进一个队伍，称号只发一份 ----

    private boolean onTeam(ChannelHandlerContext ctx, TeamPacket p) {
        String team = p.getName();
        TeamProperties props = p.getProperties();
        List<String> players = folded.get(team);
        switch (p.getAction()) {
            case REGISTER -> {
                if (players != null) leave(ctx, team);
                Collection<String> entries = entries(p);
                movedAway(entries);
                if (!canFold(entries, props)) {
                    plain.put(team, new ArrayList<>(entries));
                    return false;
                }
                plain.remove(team);
                fold(ctx, team, props, entries);
                return true;
            }
            case UPDATE -> {
                if (players == null) {
                    List<String> alone = plain.get(team);
                    if (alone == null || !canFold(alone, props)) return false;
                    plain.remove(team);
                    fold(ctx, team, props, alone); // 客户端会把人从原队伍移过来
                    ctx.write(TeamPacket.unregister(team));
                } else if (rules.equals(rules(props))) {
                    restyle(ctx, props);
                } else { // 这个人的名牌规则和大家不一样了（比如被隐藏）：拆出来，以后照原样发
                    leave(ctx, team);
                    plain.put(team, players);
                    ctx.write(new TeamPacket(TeamPacket.TeamAction.REGISTER, team, props, new StringCollection(players)));
                }
                return true;
            }
            case UNREGISTER -> {
                plain.remove(team);
                if (players == null) return false;
                leave(ctx, team);
                return true;
            }
            case ADD_PLAYER -> {
                movedAway(entries(p));
                if (plain.containsKey(team)) plain.get(team).addAll(entries(p));
                if (players == null) return false;
                players.addAll(entries(p));
                ctx.write(new TeamPacket(TeamPacket.TeamAction.ADD_PLAYER, shared, null, p.getEntries()));
                return true;
            }
            case REMOVE_PLAYER -> {
                if (plain.containsKey(team)) plain.get(team).removeAll(entries(p));
                if (players == null) return false;
                List<String> gone = new ArrayList<>(entries(p));
                gone.retainAll(players);
                players.removeAll(gone);
                if (!gone.isEmpty()) ctx.write(new TeamPacket(TeamPacket.TeamAction.REMOVE_PLAYER, shared, null, new StringCollection(gone)));
                return true;
            }
        }
        return false;
    }

    private boolean canFold(Collection<String> players, TeamProperties props) {
        return players.size() == 1 && animated.test(players.iterator().next()) && (shared == null || rules.equals(rules(props)));
    }

    private void fold(ChannelHandlerContext ctx, String team, TeamProperties props, Collection<String> players) {
        if (shared == null) {
            shared = team.charAt(0) + "~slatt"; // 第一个字符决定组的先后；组内客户端会按名字排，和原来一样
            rules = rules(props);
            look = look(props);
            ctx.write(new TeamPacket(TeamPacket.TeamAction.REGISTER, shared, props, new StringCollection(players)));
        } else {
            restyle(ctx, props);
            ctx.write(new TeamPacket(TeamPacket.TeamAction.ADD_PLAYER, shared, null, new StringCollection(players)));
        }
        folded.put(team, new ArrayList<>(players));
    }

    /** 把一个队伍从合并的队伍里拿掉；最后一个走了就把合并的队伍也删掉 */
    private void leave(ChannelHandlerContext ctx, String team) {
        List<String> players = folded.remove(team);
        if (folded.isEmpty()) {
            ctx.write(TeamPacket.unregister(shared));
            shared = null;
        } else if (!players.isEmpty()) { // 只移除确实还在里面的人，否则客户端会报错掉线
            ctx.write(new TeamPacket(TeamPacket.TeamAction.REMOVE_PLAYER, shared, null, new StringCollection(players)));
        }
    }

    /** 这些人被放进了别的队伍，客户端会自动把他们从合并的队伍里移走，这里跟着记下 */
    private void movedAway(Collection<String> players) {
        for (List<String> l : folded.values()) l.removeAll(players);
        for (List<String> l : plain.values()) l.removeAll(players);
    }

    /** 样子变了才发，而且全组只发一份 */
    private void restyle(ChannelHandlerContext ctx, TeamProperties props) {
        byte[] now = look(props);
        if (Arrays.equals(now, look)) return;
        look = now;
        ctx.write(new TeamPacket(TeamPacket.TeamAction.UPDATE, shared, props, null));
    }

    private static Collection<String> entries(TeamPacket p) {
        return p.getEntries().getEntry() != null ? List.of(p.getEntries().getEntry()) : List.copyOf(p.getEntries().getEntries());
    }

    private static List<Object> rules(TeamProperties p) {
        return Arrays.asList(p.getNameVisibility(), p.getCollisionRule(), p.getColor(), p.isAllowFriendlyFire(), p.isCanSeeFriendlyInvisibles());
    }

    /** 前后缀编码后的内容。队伍的显示名每人不同，但玩家看不到，不参与比较 */
    private byte[] look(TeamProperties p) {
        ByteBuf buf = Unpooled.buffer();
        new TeamProperties(TextHolder.empty(), p.getPrefix(), p.getSuffix(), p.getNameVisibility(), p.getCollisionRule(), p.getColor(), false, false).encode(buf, version);
        return ByteBufUtil.getBytes(buf);
    }
}
