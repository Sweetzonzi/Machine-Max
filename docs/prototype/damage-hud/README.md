# 命中反馈横幅 · 静态打样

纯前端静态预览：只做命中那一瞬间的反馈，不提供目标的血量与损伤状态。无脚本、无动画、无外部依赖，双击 `index.html` 即可打开。

## 目录

| 路径             | 内容                                                     |
| ---------------- | -------------------------------------------------------- |
| `index.html`     | 预览页：画面位置、八档结果、数字怎么涨、说明             |
| `css/tokens.css` | 设计令牌：层级色、结果色、字体                           |
| `css/banner.css` | 横幅组件样式（`.banner` 及其子元素），实现时直接搬       |
| `css/page.css`   | 预览页骨架样式，只服务这份预览                           |
| `icons/*.svg`    | 图标，48×48 视框，单色                                   |

## 图标与档位

| 档位       | 文件                           | 颜色      | 占位分值 |
| ---------- | ------------------------------ | --------- | -------- |
| 跳弹       | `icons/ricochet.svg`           | `#b4bec0` | 0        |
| 未击穿     | `icons/no-penetration.svg`     | `#b4bec0` | 0        |
| 履带吸收   | `icons/track-absorbed.svg`     | `#d8c36a` | +5       |
| 击穿       | `icons/penetration.svg`        | `#ffffff` | +20      |
| 零部件摧毁 | `icons/part-destroyed.svg`     | `#ff5a4d` | +150     |
| 子系统瘫痪 | `icons/subsystem-paralyzed.svg`| `#ffd166` | +225     |
| 击落       | `icons/part-detached.svg`      | `#ff9f43` | +180     |
| 载具摧毁   | `icons/vehicle-destroyed.svg`  | `#ff3b30` | +500     |
| 命中标记   | `icons/hit-marker.svg`         | `#ff5a4d` | —        |
| 准星       | `icons/crosshair.svg`          | `#e8eded` | —        |

准星与命中标记是预览场景里的参照物，不属于横幅本体。

补充图标不进八档结果，供履带断开、维修、获得经验、击杀一类事件使用：

| 用途     | 文件                     | 颜色      |
| -------- | ------------------------ | --------- |
| 履带断开 | `icons/track-broken.svg` | `#ff9f43` |
| 维修     | `icons/repair.svg`       | `#6ee7a8` |
| 获得经验 | `icons/exp.svg`          | `#e8eded` |
| 击杀实体 | `icons/kill.svg`         | `#ff3b30` |

- 履带断开沿用履带吸收的骨架（同一条带子、三个负重轮），上履带断成 16 格的两段、断口中间打一个叉。颜色取击落的橙，因为两者都是结构断开。
- 维修与获得经验不是损伤档，颜色只写在 SVG 根节点上，不占 `--c-*` 结果令牌；将来要给它们做横幅强调色，再按「一档一个颜色」补令牌。
- 击杀实体沿用最重档的深红，与载具摧毁同色：两者都是终结性结果，区分靠图形——骷髅对坦克剪影。它的眼窝、鼻腔与齿缝是深色 `#1b0f0f`，和瘫痪、载具摧毁一样需要深色底板。
- 四个图标都不带字母。横幅图标按格子边长的 56% 渲染，最小一档只有 18 px，字母在那个尺寸会糊成一团；含义交给图形，文字留给明细行。

## 图标怎么用

- 每个 SVG 的根节点带 `color` 属性作为默认色，图形用 `currentColor` 画。
- 直接引用：`<img src="icons/penetration.svg" alt="">`，颜色取文件里的默认值。
- 内联进页面时，用 CSS 的 `color` 覆盖根节点即可换色（`color` 作为表现属性的优先级最低）。
- `subsystem-paralyzed.svg` 与 `vehicle-destroyed.svg` 里有深色 `#1b0f0f` 的裂纹与交叉，底板需要是深色。
- 颜色在两处定义：`css/tokens.css` 里的 `--c-*` 变量（横幅的强调色与谓词色）和 SVG 根节点。改色时两边一起改。

## 横幅结构

```html
<div class="banner t4 f-veh">
  <div class="bn-head">
    <div class="bn-icons">
      <span class="bn-ic"><img src="icons/vehicle-destroyed.svg" alt=""><b>×1</b></span>
      <span class="bn-ic"><img src="icons/penetration.svg" alt=""><b>×36</b></span>
    </div>
    <div class="bn-score">2000</div>
  </div>
  <div class="bn-lines">
    <p class="bn-line sum l2"><span class="t"><i></i>部件</span><span class="d">命中 炮塔 <b class="n">×41</b></span><span class="s">+720</span></p>
    <p class="bn-line l2 v-part"><span class="t"><i></i>部件</span><span class="d"><span class="v">摧毁</span> 炮塔附加装甲·左</span><span class="s">+150</span></p>
  </div>
</div>
```

- `.t0`–`.t4` 是尺寸档，`.f-*` 是强调色档（跟随本次横幅里最重的一档结果），`.l1`/`.l2`/`.l3` 是明细行的层级，`.v-*` 是谓词色。
- 图标超过六个时给 `.bn-icons` 加 `wrap`，折到第二行。

## 排版规则

- **图标行**：整行靠右贴着总分，新出现的档位排在最左边，队列向左生长；图标右下角是这一档在本次横幅里的次数。
- **累计得分**：最右的大数字是横幅出现以来累计拿到的分数，只涨不减；横幅消失后图标、次数、明细、分数全部清零。
- **明细行**：类型、条目、分数三列各自靠左，列宽固定。谓词在前，对象在后。
- **高频命中**：跳弹、未击穿、履带吸收、击穿按层合成一行「命中 最近命中的部件 ×N +合计」；摧毁、瘫痪、击落按发生顺序逐条追加。
- **位置**：准星左下方；准星上只留一个很小的命中标记。

## 未定项

- 分值是占位。
- 横幅的停留时长、出现与消失的动画、音效。
- 数据来源：命中结果、部件名、子系统名由实现提供，这份预览里的名字取自 M1A2 SEP 内容包。
