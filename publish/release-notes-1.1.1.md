## Maid Mining 1.1.1 · 矿透女仆

Choose **one** file for your Minecraft version. Install it alongside **Touhou Little Maid 1.5.3 or later** for the same loader on both client and server. Replace the old Maid Mining jar.

| Minecraft | Loader | Java | File |
| --- | --- | --- | --- |
| 1.20.1 | Forge 47.4.22+ | 17 | `maidmining-1.1.1-forge-1.20.1.jar` |
| 1.21.1 | NeoForge 21.1.219+ | 21 | `maidmining-1.1.1-neoforge-1.21.1.jar` |

### Mining and safety

- Maids prioritize adjacent blocks of the same ore, including deepslate variants. Each maid reserves a separate target and avoids removing another maid’s footing.
- Maids check support before digging down and look for a short detour around pits or blocked tunnels. After repeatedly failing to reach targets, they can return to previously checked footing when teleport fallback is enabled.
- Maids check for spreading lava and unstable gravel. During mining, emergency recovery looks for a dry landing when a maid is buried, runs low on air, falls too far or enters lava. It requires a safe loaded destination and cannot prevent all damage.
- Overflow no longer fills an empty offhand and accidentally changes the ore filter. Nearby stacks of common rubble from the same maid can merge. Maids share search offsets and scan loaded chunk sections directly.

### 中文更新说明

- 优先沿同种矿脉连续开采。多名女仆分别预约矿点，避免重复挖掘和破坏同伴脚下的支撑。
- 下挖前检查落脚点，遇到深坑或障碍时尝试绕路。修复竖井边缘反复挖空气、台阶来回跳动和连续换目标仍被困住的问题。
- 检查岩浆蔓延和沙砾塌方。女仆在挖矿时被埋、即将缺氧、长距离下坠或接触岩浆，会尝试返回已加载的安全位置。紧急救援不能保证免伤。
- 背包装满后，溢出的石料不会再占用空副手并误改筛选条件。相邻的常见石料掉落物可以合堆，减少地面实体开销。
- 1.1.0 用户可保留原配置。请选择匹配加载器的文件替换旧版，客户端和服务端都需安装。

[Forge source](https://github.com/leyuezhida/maidmining/tree/v1.1.1) · [NeoForge source](https://github.com/leyuezhida/maidmining/tree/v1.1.1-neoforge) · [Report an issue](https://github.com/leyuezhida/maidmining/issues)
