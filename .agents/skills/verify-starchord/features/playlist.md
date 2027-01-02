# 创建歌单与移除可用曲目

用户用第一首歌创建 StarMix，然后向同一个歌单追加曲目并移除最后一首。

## Sub-features

- `mix-create` 在歌曲菜单中新建歌单并加入首曲。
- `mix-append` 依次追加其余三首，核对顺序。
- `mix-remove` 从歌单移除 Delta，保留前三首。

## How to get to it (user POV)

- 「我的 → 全部曲库」中，点击对应歌曲的「更多 → 加入歌单」。第一次选择「新建歌单」，其余选择 StarMix。
- 在「我的」页的「音乐」分区点 StarMix，打开 Delta 的「更多 → 从歌单移除」。
- 空歌单也可以在「我的 → 新建歌单」创建。播放页也有「加入歌单」。这两个入口未包含在本场景中。

## Driving it with verify-starchord

Preconditions: [WebDAV 同步](webdav.md) 已得到四条记录。

- **加入。** 匿名和具名场景都按 Alpha、Bravo、Cedar、Delta 的顺序操作。检查 `02-playlist` 中的歌单名、数量、四行顺序、「播放全部」和每行的「更多」。
- **移除。** 脚本点击 Delta 对应的菜单。检查 `03-removed` 中只剩 Alpha、Bravo、Cedar。下一段还会从设置返回歌单再次核对。

## Gotchas

- 点击歌曲标题会启动播放。脚本只使用同一行的菜单。
- 从歌单移除曲目和删除服务器是不同的操作。记录这两次操作之间的状态，不能只看最终结果。
