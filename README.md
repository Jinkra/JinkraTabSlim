# JinkraTabSlim

给 TAB 插件省带宽，画面不变；满 15 人自动分两栏。

## 要求

Velocity 4.4.1，并装有 [TAB](https://github.com/NEZNAMY/TAB) 6.1.0 和 VelocityScoreboardAPI 2.1.3。

## 说明

TAB 的动态称号会给每个玩家各发一份相同的更新，人一多，流量就成倍增加。这个插件在发出之前把它们合并，玩家看到的画面不变。

另外，满 15 人时在列表末尾补几个空格子，让客户端提前分成两栏（原版要超过 20 人）。空格子只存在于客户端里，不占名额，也不影响在线人数。

- 合并头顶称号只对名为 `slatt` 的权限组生效，用在别处要改 `TabSlimPlugin.java` 里的 `GROUP`。
- 用到了 Velocity 的内部类，换 Velocity 版本前要重新编译和测试。
- 不想用了，删掉 jar 再重启代理即可，TAB 照常工作。

## 安装

从 [Releases](https://github.com/Jinkra/JinkraTabSlim/releases) 下载 `JinkraTabSlim.jar`，放进代理的 `plugins` 文件夹，重启。

旧名 SlattTabSlim。换的时候删掉旧 jar，**不要两个一起装**。

## 编译

需要 JDK 25 以上。把依赖放进 `libs` 文件夹：

- `velocity-4.4.1-*.jar`
- `TAB.v6.1.0.jar`
- `VelocityScoreboardAPI.v2.1.3.jar`

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1 -Jdk "JDK 所在的文件夹"
```

成品是 `dist\JinkraTabSlim.jar`。

## 其他插件

[JinkraLittleSkin](https://github.com/Jinkra/JinkraLittleSkin)、[JinkraTune](https://github.com/Jinkra/JinkraTune)、[JinkraConsole](https://github.com/Jinkra/JinkraConsole)、烟花秀 [JinkraFireworks](https://github.com/Jinkra/jinkra-firework)

© Made by [Jinkra](https://jinkra.slatt.cn)
