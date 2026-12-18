# 锁定标记原型

目标指示器 / 座位目标传感器在 HUD 上的三态标记：发现、下一个、锁定。静态页，不含动效。

直接用浏览器打开 `index.html`（三态规格）与 `overview.html`（同屏总览）即可，不需要构建。

## 文件

| 路径 | 内容 |
| --- | --- |
| `index.html` | 三态并排、构件拆解（放大）、四种背景对比、规格表 |
| `overview.html` | 标记按 1:1 叠在实机截图上，观察密度与层级 |
| `font-size.html` | 发现与下一个的文字在 5–9px 下的对比，调 `--lk-small-size` 时用 |
| `css/lock-hud.css` | 标记组件本身，只依赖 CSS 变量与 class |
| `css/page.css` | 原型页面的外框、说明文字、候选底色切换、放大镜 |
| `assets/scene.png` | 总览页背景，取自 `run/screenshots/2026-12-19_01.49.44.png` |
| `assets/mm-field.ttf` | HUD 字体，取自 `prototype/weapon-hud-components/assets/mm-field.ttf` |

## 三态

三态统一用 45° 尖括号，不画闭合框。

| 状态 | class | 定位盒 | 臂长 | 线宽 | 颜色 | 文字 |
| --- | --- | --- | --- | --- | --- | --- |
| 发现 | `lk--found` | 16px | 6px | 1px | `--lk-base-rgb`，α `--lk-found-alpha`（.55） | 名称 `--lk-name-size`（8px），在 ∨ 右侧 |
| 下一个 | `lk--next` | 28px | 8px | 2px | `--lk-next-rgb`（255,210,63） | `NEXT` `--lk-small-size`（5px）+ 名称 `--lk-name-size`（8px），两行 |
| 锁定 | `lk--lock` | 48px | 8px | 2px | `--lk-lock-rgb`（255,74,74） | 名称 12px 在引线上方，距离 12px 在引线下方 |

- **发现**：目标点上方一个 ∨，尖角落在目标点上。
- **下一个**：上下各一个尖括号（∨ / ∧），尖角各离目标点约 4px。
- **锁定**：左右各一对尖括号（›› / ‹‹），内侧尖角各离目标点约 6px；右侧引线与目标点同高。

定位盒是标记在屏幕上的锚定方块，边长固定、不随距离缩放，标记整体以它为中心对齐目标点。

## 用法

```html
<link rel="stylesheet" href="css/lock-hud.css">

<!-- 发现 -->
<div class="lk lk--found">
  <i class="lk-v lk-v--down"></i>
  <span class="lk-found-name">苦力怕</span>
</div>

<!-- 下一个 -->
<div class="lk lk--next">
  <i class="lk-v lk-v--down"></i>
  <i class="lk-v lk-v--up"></i>
  <div class="lk-next-text">
    <span class="lk-next-tag">NEXT</span>
    <span class="lk-next-name">苦力怕</span>
  </div>
</div>

<!-- 锁定 -->
<div class="lk lk--lock">
  <div class="lk-pair lk-pair--start"><i class="lk-c lk-c--right"></i><i class="lk-c lk-c--right"></i></div>
  <div class="lk-pair lk-pair--end"><i class="lk-c lk-c--left"></i><i class="lk-c lk-c--left"></i></div>
  <div class="lk-callout">
    <span class="lk-lock-name">绵羊</span>
    <i class="lk-leader"></i>
    <span class="lk-lock-dist">0186</span>
  </div>
</div>
```

尖括号是「两邻边描边的小方盒转 45°」，四个朝向只换描哪两条边（`lk-v--down` / `lk-v--up` / `lk-c--right` / `lk-c--left`）。组件只用边框、`transform` 与伪元素，不依赖 SVG、canvas 或 JS。

## 候选底色

页头的「候选底色」是纯 CSS 单选切换（绿 / 冷白 / 青 / 洋红），改写所有标记的 `--lk-base-rgb`，不需要 JS。换成任意颜色时改 `css/page.css` 里 `.page .lk` 的 `--lk-base-rgb`，或者在别的容器上写：

```css
.my-hud .lk { --lk-base-rgb: 232, 244, 255; }
```

组件自身在 `.lk` 上声明了同名变量的默认值，外部覆盖需要选择器比 `.lk` 更具体（后代选择器即可）。

绿色候选在正午草地这类绿色地形上几乎看不见（见 `index.html` 第 3 节「正午草地」），实际取值要按常见地形定。

## 已知限制

- 尖括号是 45° 斜线，浏览器会做抗锯齿，不像素级锐利；直线部分（引线、文字）按整数像素摆位。
- 5px 下拉丁字母（`NEXT`）仍读得出，中文名称在 5–6px 糊成色块，7px 勉强，8px 才读得出（见 `font-size.html`）。游戏内名称来自 `Target#label`，所以名称取 8px，`NEXT` 取 5px。
- 名称与标注都固定放在标记右侧：目标贴近屏幕右缘时会出屏，候选密集时相邻名称可能互相压住。翻边与避让留到实现时处理。
- 距离不在 `Target` 接口里，需要 HUD 侧用相机到 `Target#point` 现算；原型里的数字是手写的。
- 深色描边垫在亮线两侧，线端不描。
- 动效（下一个的呼吸、锁定的收拢）不在本页范围。
- 组件是否能在 AUI 页面里原样使用没有验证。

## 相关

`docs/prototype/damage-hud` 已迁到 `prototype/damage-hud`，原型统一放在仓库根的 `prototype/` 下。
