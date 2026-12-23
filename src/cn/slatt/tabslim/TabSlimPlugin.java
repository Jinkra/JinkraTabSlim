package cn.slatt.tabslim;

import com.google.inject.Inject;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.network.Connections;
import io.netty.channel.Channel;
import me.neznamy.tab.api.TabAPI;
import me.neznamy.tab.api.TabPlayer;
import org.slf4j.Logger;

/**
 * 给 TAB 省流量，画面不变。TAB 会给每个团队成员单独发一份一模一样的彩虹称号，人一多流量就成倍涨；这里在发出去之前合并。
 * 另外，满 15 人时补几个空格子，让列表提前分成两栏（见 Padding）。
 * 不想用了，删掉这个 jar 再重启代理即可，TAB 照常工作。
 */
public final class TabSlimPlugin {
    /** 称号会动、而且全组都一样的组：头顶名牌归到同一个队伍 */
    private static final String GROUP = "slatt";
    private final Logger logger;

    @Inject
    public TabSlimPlugin(Logger logger) { this.logger = logger; }

    @Subscribe(order = PostOrder.FIRST)
    public void onLogin(PostLoginEvent event) {
        if (!(event.getPlayer() instanceof ConnectedPlayer player)) return;
        Channel channel = player.getConnection().getChannel();
        SlimHandler handler = new SlimHandler(player.getProtocolVersion(), TabSlimPlugin::isAnimated,
                player.getUniqueId().getMostSignificantBits() != 0, logger); // 基岩版的列表本来就不分栏，不补（Floodgate 给的编号前半段是 0）
        // 紧挨着编码器：TAB 自己的处理先做完，再轮到这里
        channel.eventLoop().execute(() -> {
            if (channel.isActive() && channel.pipeline().get(Connections.MINECRAFT_ENCODER) != null)
                channel.pipeline().addAfter(Connections.MINECRAFT_ENCODER, "jinkra-tabslim", handler);
        });
    }

    private static boolean isAnimated(String playerName) {
        TabPlayer p = TabAPI.getInstance().getPlayer(playerName);
        return p != null && GROUP.equals(p.getGroup());
    }
}
