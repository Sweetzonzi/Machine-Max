# Machine-Max 图标与 MMX 字标

为模组图标设计 MMX 字标。字形是宽体方肩无衬线，四条路径由等厚笔画求并集得到，不依赖任何字体文件，因此不会出现字体缺失或授权问题。

## 当前参数

| 项 | 值 |
| --- | --- |
| 字高 | 100（局部单位） |
| 笔画厚 | 24，各方向按自身垂直厚度计算 |
| 倾角 | 20° |
| M 宽 | 140 |
| M–M 底边空隙 | 12 |
| M–X 底边空隙 | 9 |
| X 两条斜杠 | 34° / 56° |
| 配色 | 底 `#0E1013` · 红 `#E5352B` · 白 `#F4F4F1` |

字距一律按底边量。斜体字的最右点落在顶边、最左点落在底边，若用包围盒边界相加，实际空隙会凭空多出一个斜距（倾角 20° 时为 36 单位），数字上收紧而视觉上几乎不动。

## 文件

| 文件 | 内容 |
| --- | --- |
| `mmx-wordmark.svg` | 导出的纯字标，透明底，坐标已烘焙，无 transform；`m-1` / `m-2` / `x-back` / `x-slash` 四条路径 |
| `index.html` | 预览页：四个变体、方形图标、横版组合，以及 128 / 64 / 32 px 下的检查 |
| `preview.png` | 预览页截图 |
| `make_wordmark.py` | 生成脚本，同时产出 SVG 与上面三个对照页 |
| `gap-compare.html` | M–M 字距对照（0 / 3 / 6 / 9 / 12 / 20） |
| `gap-x-compare.html` | 固定 M–M=12，只变 M–X（6 / 9 / 12 / 15 / 18） |
| `letterforms.html` | 字形放大，带字高线 |

## 重新生成

```bash
python make_wordmark.py            # index.html + preview 用的 SVG
python make_wordmark.py --compare  # M–M 字距对照页
python make_wordmark.py --gx       # M–X 字距对照页
python make_wordmark.py --lab      # 字形放大页
```

需要 Python 3 与 `shapely`（笔画求并集）。`preview.png` 由浏览器截图，不参与脚本生成。

## 接入游戏

NeoForge 的 `logoFile` 只接受 PNG，文件放在源码集根目录（`src/main/resources/`），文件名限 `[a-z0-9_.-]`。SVG 是母版，PNG 由它导出，建议 512×512 与 1024×1024 两档。`neoforge.mods.toml` 里这一项目前仍是注释状态。

美术资源按 CC BY-NC 4.0 发布，字标为自绘字形，没有引入第三方字体或图标素材。
