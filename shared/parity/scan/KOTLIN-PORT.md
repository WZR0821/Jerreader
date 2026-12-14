# 拍照导入漫画：Swift 参考实现 → Kotlin（安卓）移植说明

对象：`scan-eval/scan-core/swift/*.swift`（11 个文件，纯 Foundation，无 UIKit/CoreImage）。
对拍样例：本目录 `functions.json`、`fx01…fx04/`（含义见 `scan-eval/tool/Fixtures.swift` 文件头）。
写法：只写代码里实际有的。行号指 2026-12-10 写本文件时的源码；源码改了以源码为准。
**未确认**、**未验证** 的地方单独标出，见第 6 节。注释和代码不一致的地方以代码为准，已在第 4 节列出。

---

## 1. 总览

### 1.1 处理链（`scanPhoto`，ScanPipeline.swift:115）

| # | 步骤 | 输入 → 输出 | 坐标系 / 尺寸 | 依赖系统识字 |
|---|---|---|---|---|
| 0 | 读入 | JPEG/PNG → `RGBImage`（r、g、b 三个 Float 平面，0–255） | 原图像素，已按 EXIF 转正，尺寸 = 原图 | 否 |
| 1 | 工作图 | `areaResize` 三通道，`fitLongSide(workLong=1600)` | 工作图像素；长边 ≤ 1600，≤ 1600 时不缩（`areaResize` 同尺寸原样返回） | 否 |
| 2 | 分出页面 `detectPage(work)` | 工作图 → `PageDetection?` | 全部是**工作图像素**，四角按**照片方位** tl,tr,br,bl；内部在分析图（长边 480，`areaResize` 再缩一次）上粗找，再回工作图精修 | 否 |
| 3 | 页面映射 | `det.pageMap()` → `QuadMap` 或 `CurvedQuadMap`，再包一层 `ScaledMap(s = src.width / work.width)` | 映射输入 (u,v)∈[0,1]²（u 向右 v 向下，**照片方位**），输出**原图像素**。没找到页面：整张图四边各内收 2% 的 `QuadMap` | 否 |
| 4 | 柱面展平（可选） | 弯边够明显才做，`CylinderMap(base: map, axis, focal, center)` | 仍是原图像素的 `PageMap`；估出的长宽比不在 (0.45, 2.2) 就退回第 3 步的映射 | 否 |
| 5 | 判方向用小图 | `outputSize(map, maxLong: 1600)` 定尺寸，`warpPage(work, ScaledMap(map, 1/s), sourceScale: 1)` | 小图 ≤ 1600 长边，**照片方位、未转正**，取样源是工作图不是原图 | 否 |
| 5a | 质量提示 | `assessQuality(small.luma())` | 在未转正的小图亮度上算 | 否 |
| 5b | 判方向 | `decideOrientation(small, fallback, read:)` → `quarters`（页面要顺时针转几个 90°） | 见 1.2 | **是**（只有这一步） |
| 6 | 全分辨率矫正 | `outputSize(map, maxLong: 3000)` 定尺寸 `fw×fh` 和超采样比 `sc`；`warpPage(src, map, fw, fh, sourceScale: sc)` | 输出页面，照片方位 | 否 |
| 7 | 转正 | `rotate90(page, quarters)`（顺时针） | 转后宽高按需对调 | 否 |
| 8 | 跨页切分 | `findSpreadSplit(page.luma())`，有切点则按 `rightToLeft` 排成 [右, 左]（日漫默认） | 切点是转正后页面的列号 | 否 |
| 9 | 增强 | 每一片 `enhancePage`：纸白曲面均衡 → 去黄 → 判灰度 → 色调曲线 → 锐化 → 四边各裁 0.6% | 输出尺寸比矫正后小 `2·round(w·0.006)` × `2·round(h·0.006)` | 否 |

`ScanOptions` 默认值：`workLong=1600, maxOutputLong=3000, orientationLong=1600, flatten=true, flattenMinBow=0.006, splitSpreads=true, rightToLeft=true, focal35=nil, enhanceOutput=true, orientationOverride=nil`。

要点：
- 第 5 步的小图取样自**工作图**（缩放过一次），第 6 步取样自**原图**。两步用同一个 `map`，只是 5 里套了 `ScaledMap(1/s)`。
- 转正（第 7 步）是在矫正出来的图上转的，**不是**重排四角。页面映射、检测结果、`SideFit` 都一直是照片方位。
- 质量提示 `lowContrastBackground = (det?.method == "lines") || det == nil`；`orientationUnsure = (orientationOverride == nil) && (四个方向分数最大值 < 3)`。
- 柱面展平的触发逻辑（ScanPipeline.swift:136–150）：`tb` = 上、下边弯度（弯边离弦最大距离 / 弦长）的较大者，`lr` = 左、右边的较大者；`axis = tb ≥ lr ? 0 : 1`，`bowNeeded = max(tb, lr)`；若 `gutterSide` 是上/下（0、2）则 `axis=1, bowNeeded=lr`，是左/右（1、3）则 `axis=0, bowNeeded=tb`；`bowNeeded ≥ 0.006` 才做。焦距 `focalPixels` = (EXIF 35mm 等效焦距，没有按 26) / 43.27 × **原图**对角线像素；主点取原图中心。

### 1.2 系统识字：只有判方向用，经 `read` 闭包注入

`read: (Plane) async -> [TextObservation]`。`TextObservation { kana, kanji, dirX }`，权重 `kana + 0.6·kanji`。

Mac/iOS 参考实现（`tool/OCR.swift: visionLines`）：Vision `VNRecognizeTextRequest`，`recognitionLevel=.accurate`，`usesLanguageCorrection=true`，`recognitionLanguages=["ja-JP"]`，**不设置信度门槛**，每个观测取 `topCandidates(1)` 的文字，数假名（U+3041–309F、U+30A0–30FF、U+31F0–31FF）和汉字（U+4E00–9FFF、U+3400–4DBF），`dirX = topRight.x − topLeft.x`（归一化坐标，只用符号：正 = 这行字在图上是从左往右的正向；倒置的行 TR 在 TL 左边）。

`read` 的输入是灰度 `Plane`（白底黑字，0–255）：要么是 `restackVerticalText` 重排出的横行图，要么是整页亮度。`dirX` 的符号是整个方向判断的依据。

安卓对应 ML Kit（Text Recognition v2 日文）。**行方向的行为没验证**：
- ML Kit 对倒置横行是否像 Vision 一样自动转过来读、`cornerPoints`（或 `angle`）在倒置行上是否反映文字自身方向，没有在任何设备上试过。
- 要自己找办法得到“这一行文字在图上是正的还是倒的”，才能填 `dirX` 符号。**这是移植里最大的不确定项**，建议先写一个只喂重排图、四个方向各读一次的小测试（对照 Mac 上 `scan orienttest` 的输出）再决定。
- 备选：`decideOrientation` 的接口只要 `up/down` 两个分数，换成别的判行方向手段也行，核心逻辑不变。

识字调用次数：每页最多 4 次读（重排图 → 整页直读 → 横过来的方向的重排图和整页直读）；见第 3 节 `decideOrientation`。

---

## 2. 约定

1. **像素**：所有图都是行优先的 `FloatArray`（`data[y*width + x]`）。彩色图是 r、g、b 三个平面，量纲 0–255，不归一化。亮度 `luma = 0.299 r + 0.587 g + 0.114 b`（Float，按此顺序加）。
2. **连续坐标**：像素 (i, j) 占 [i, i+1)×[j, j+1)，中心在 (i+0.5, j+0.5)。
3. **双线性取样** `Plane.sample(x, y)`（ScanImage.swift:41）：先 `fx = x − 0.5`，`x0 = floor(fx)`，权重 `ax = fx − x0`；四个邻点用 `at()` 钳到边（clamp-to-edge）；先横向插值再纵向（`top = v00 + (v10−v00)·ax`，`bot = …`，`top + (bot−top)·ay`）。全程 Float。
4. **浮点**：像素运算用 Float；几何（`Pt`、`Line`、`Homography`、`Quad`、拟合、`PageMap`）用 Double。两者交界处一律照源码的转换点写，见第 4 节。
5. **`rotate90(p, quarters)`**：顺时针 q×90°，`q = ((quarters % 4) + 4) % 4`。旧点 (x, y)、旧尺寸 w×h：
   - q=1：新尺寸 h×w，`(nx, ny) = (h−1−y, x)`
   - q=2：新尺寸 w×h，`(w−1−x, h−1−y)`
   - q=3：新尺寸 h×w，`(y, w−1−x)`
   - 连续坐标版 `rotatePoint90`：q=1 `(h − p.y, p.x)`，q=2 `(w − p.x, h − p.y)`，q=3 `(p.y, w − p.x)`（w、h 是旋转前尺寸）。
   - 对拍：`functions.json → rotate90_3x2`（3×2 的 `[1,2,3,4,5,6]`；q=1 得 2×3 的 `[4,1,5,2,6,3]`）。
6. **四角顺序**：`Quad(tl, tr, br, bl)`，即左上、右上、右下、左下，沿图像坐标（y 向下）顺时针。`orderClockwise(pts)`：按相对质心的 `atan2(y−cy, x−cx)` 升序排，再把 `x+y` 最小的点转到第一位。有向面积 `signedArea`：顺时针（y 向下视觉上）为正。
7. **两种命名**：
   - **照片方位**：检测器的输出（`PageDetection.quad`、`SideFit`、`pageMap()`、`expected.json` 的 `corners` / `coarseCorners` / `truthCorners`）。tl 就是照片里位置最靠左上的那个角，top/right/bottom/left 是照片里的上/右/下/左边。
   - **摆正后页面**：人工真值（`PhotoTruth.corners`）和 `Quad` 注释里的说法。tl 是页面摆正后的左上角，只是坐标仍写照片里的坐标。
   - 换算用 `rotation r`（= `orientation.quarters` = 页面要顺时针转几个 90° 才正）：
     - 摆正 → 照片：`Quad.reordered(rotationQuarters: (4 − r) % 4)`，等价于 `photo[i] = page[(i + r) % 4]`。
     - 照片 → 摆正：`page[i] = photo[(i + 4 − r) % 4]`。
     - 边同理（边 k 是角 k → 角 k+1）：`page 边 j = photo 边 (j + 4 − r) % 4`。
     - 验算（r=1）：页面 tl 在照片里是 bl（`page[0] = photo[3]`）；页面 top 边在照片里是左边（3）。与 `truth/LABELING.md` 的对照表一致。
   - `reordered` 的注释写得绕，按上面的下标公式写，不要照注释。
   - 流水线里没有用到 `reordered`；它只用在评测（`truthPhotoQuad`、云端核验）。
8. **边**：`SideFit.curve` 是从一个角到另一个角的折线。top = tl→tr，bottom = bl→br，left = tl→bl，right = tr→br。弯边是 25 个点（首、尾是两个角，中间 23 点），直边是 2 个点；`pageMap()` 用“任一边点数 > 2”判断要不要走 `CurvedQuadMap`。
9. **直线**：法向式 `x·nx + y·ny = rho`，`(nx, ny)` 已归一化；`signedDistance = nx·x + ny·y − rho`；`direction = (−ny, nx)`。法向的正负号是由构造方式决定的（`fitLine`、`Line(through:)`、`Line(theta:rho:)` 各有各的约定），有几处逻辑依赖符号（如 `gutterScore` 的 `keepPlus`、`LineProfile` 的 plus/minus 一侧），照源码构造，不要“规整”。

---

## 3. 逐函数表

“对拍”列：`F:` = `functions.json` 的键；`E:` = 四个 `fx*/expected.json` 的字段；`W` = `expected-warp.png`；`O` = `expected-output.png`；“无”= 没有直接样例，只能通过整链结果间接发现问题。
参数默认值写在函数后面的括号里（来自 `DetectorParams` / `EnhanceParams` / `ScanOptions` 或函数签名）。

### 3.1 ScanImage.swift：像素与基础运算

| 函数 | 输入 → 输出 | 要点和参数 | 对拍 |
|---|---|---|---|
| `Plane.at(x,y)` | 整数坐标 → Float | 钳到边 | 无（见 `bilinearSample_ramp` 的 `[-1,2]`、`[6.5,4.5]`） |
| `Plane.sample(x,y)` | Float 连续坐标 → Float | 见约定 3 | F: `bilinearSample_ramp`（7×5 的 `ramp[i]=i*7%255`；`[1.3,2.7]→113.4`，`[-1,2]→73.5`） |
| `RGBImage(rgba:)` / `toRGBA` | 8 位 RGBA ↔ 三平面 | `toRGBA`：`clampByte`＝非正和 NaN → 0，≥255 → 255，其余 `UInt8(v + 0.5)`（截断，即四舍五入）；alpha 固定 255 | 间接：W、O 的像素 |
| `luma()` | → Plane | 权重 0.299/0.587/0.114，Float | 无 |
| `areaResize(p, dw, dh)` | → Plane | 精确面积平均（盒子宽 = 缩放比），先横后竖，**只用于缩小**；尺寸相同原样返回。权重 `areaWeights`：输出格 j 覆盖源区间 [j·s, (j+1)·s)，s = src/dst（Double），权重 = 重叠长度 / s（算完转 Float）；横向累加 `acc += src·w` 按 i 升序，纵向对 `out[drow+x] += tmp[srow+x]·w` 按 i 升序 | F: `areaResize_7x5_to_3x2`；E: `analysisSize`（间接，整链都过一遍） |
| `bilinearResize` | → Plane | 流水线里没用，只有合成样本评测用 | 无（可不移植） |
| `fitLongSide(w,h,long)` | → (w,h) | 长边 ≤ long 原样；否则 `s = long/max(w,h)`（Double），每边 `max(1, Int((边·s).rounded()))` | E: `workSize`、`analysisSize` |
| `gaussianBlur(p, sigma)` | → Plane | σ ≤ 0 原样返回；核半径 `r = Int((3σ).rounded(.up))`；核 `expf(−Float(i·i) / (2σσ))`，**先求和再除**（归一化）；可分离，先横后竖，边界钳到边；累加顺序：横向 i 从 −r 到 r，纵向同样 | F: `gaussianBlur_delta9x9_sigma1.2_row4`（9×9 中心一个 255，取第 4 行 9 个值） |
| `boxMean(p, r)` | → Plane | 窗口 (2r+1)²，边界按实际覆盖像素数平均；积分图是 **Double**，`Float(s / Double(count))` | F: `boxMean_ramp_r1` |
| `sobel(p)` | → (gx, gy) | 3×3 Sobel，**除以 8**，边界钳到边；`gx = ((c+2f+i) − (a+2d+g))/8`，`gy = ((g+2hh+i) − (a+2b+c))/8`（a..i 是 3×3 邻域从左上起逐行，按源码的名字对应） | 无 |
| `percentile(v, q)` | → Float | 拷贝、升序排序，`idx = min(n−1, max(0, Int((Float(n−1) * q).rounded())))`，**Float 乘法，rounded() = 四舍五入、.5 远离零**；空数组返回 0 | F: `percentile`（10 个数；q0.1→2，q0.5→6，q0.9→9；0.5 那个正好是 4.5 取 5） |
| `percentile255(v, q, mask)` | → Float | 256 格直方图：`b = Int(max(0, min(255, v)))`（**截断**）；`target = Int(Float(n−1) * q)`（**截断**，和上一个不一样）；返回第一个使累计 `acc > target` 的格号（整数值的 Float）；n=0 返回 0 | 间接：E: `blackPoint`（`enhancePage` 里用） |
| `rotate90`（Plane / RGB） | → 同类型 | 见约定 5 | F: `rotate90_3x2` |
| `rotatePoint90` | Pt → Pt | 见约定 5 | 无 |
| `crop(p, x0, y0, w, h)` | → Plane | 越界钳到边 | 无 |

### 3.2 ScanGeometry.swift：几何

| 函数 | 输入 → 输出 | 要点和参数 | 对拍 |
|---|---|---|---|
| `Line.init(nx,ny,rho)` | 归一化 | 三个值都除以 `hypot(nx, ny)` | 无 |
| `Line(through:a,b)` | → Line | `nx = −d.y, ny = d.x, rho = −d.y·a.x + d.x·a.y`，再归一化 | 无 |
| `Line.intersect` | → Pt? | `det = nx·o.ny − ny·o.nx`；`∣det∣ < 1e-9` 返回 nil | 无 |
| `Line.angle(to:)` | → 弧度 0–π/2 | `acos(min(1, ∣n·n'∣))` | 无 |
| `fitLine(pts, weights)` | → Line? | 加权总体最小二乘（主成分）：点数 < 2 或权和 ≤ 0 返回 nil；`theta = 0.5·atan2(2sxy, sxx − syy)`，`dir = (cosθ, sinθ)`，法向 `(−dir.y, dir.x)`，`rho = −dir.y·mx + dir.x·my` | 间接：F: `robustFitLine_c3` |
| `robustFitLine(pts, c, iterations=6)` | → (Line, inlierRatio)? | IRLS + Tukey 双权函数 `(1−r²)²`（`r = ∣d∣/c < 1`，否则 0）。**先用全部点（权 1）拟合一次**，再迭代 6 次：用当前直线算权 → 加权拟合（拟合失败就 break）。`inlierRatio = (∣d∣ < c 的点数) / max(1, n)`，用最终直线 | F: `robustFitLine_c3`（c=3；22 个点，其中 2 个离群；`nx,ny,rho,inlierRatio`） |
| `polyFit(t, y, degree, weights)` | → 系数 a0…ak? | 加权最小二乘，正规方程（元素 `Σ w·t^(r+c)`），`w ≤ 0` 的点跳过；点数 < degree+1 返回 nil；用 `solveLinear` | 无（间接：E: `sidesCurved`、`corners`） |
| `polyEval(c, t)` | → Double | Horner，从最高次往下 | 无 |
| `solveLinear(a, n)` | 增广矩阵 → 解? | **部分选主元高斯–约当**：每列在 `r > col` 里找绝对值最大者（严格 `>`，并列取先出现的）；主元 `∣pivot∣ < 1e-12` 返回 nil；换行后消去**所有其它行**（含上方），`f == 0` 跳过；最后 `a[i][n] / a[i][i]` | 间接：F: `homography_unit_to_quad` |
| `Homography.from(src, to: dst)` | 4 对点 → 单应? | 8×8 DLT，`h[8] = 1`。每对点两行：`[x,y,1,0,0,0,−u·x,−u·y ; u]`、`[0,0,0,x,y,1,−v·x,−v·y ; v]` | F: `homography_unit_to_quad`（`h` 9 个数） |
| `Homography.apply(p)` | Pt → Pt | `w = h6·x + h7·y + h8`，再除 | F: `homography_unit_to_quad` 的 `apply(0.5,0.5)`、`apply(0.25,0.8)` |
| `Quad.isConvex` | → Bool | 四个相邻边叉积同号；任何一个 `∣z∣ < 1e-9` 返回 false | 无 |
| `Quad.minInteriorAngle` | → 度 | 四个内角最小值 | 无 |
| `Quad.signedArea` / `scaled` / `meanSize` | | 鞋带公式 /2 | 无 |
| `Quad.reordered` | | 见约定 7 | 无 |
| `distanceToSegment` | | 投影参数钳到 [0,1] | 无 |
| `orderClockwise` | | 见约定 6；起点选 `x+y` 最小，并列取先出现的 | 无 |

### 3.3 ScanWarp.swift：页面映射与重采样

| 函数 / 类型 | 输入 → 输出 | 要点和参数 | 对拍 |
|---|---|---|---|
| `QuadMap(quad)` | → PageMap | 单位正方形 → 四角的单应（`Homography.from([(0,0),(1,0),(1,1),(0,1)], to: corners)`） | W（fx01、fx03、fx04 走这条） |
| `EdgeCurve.quadratic` | | 只在评测真值里用 | 无（可不移植到产品，评测要用才移植） |
| `CurvedQuadMap(quad, top, bottom, left, right, samples=65)` | → PageMap? | 先 `base = QuadMap`；再求四角→单位正方形的反向单应 `inv`。每条边：对边上每个点 p，先投到弦（首尾点连线）上得 `onChord`，用 `inv.apply(onChord)` 取沿边方向分量 s（上下边取 uv.x，左右边取 uv.y），`chordPt = base.point(s, fixed)`（上边 fixed=0、下边 1；左边 0、右边 1），偏移 `ds = p − chordPt`；再用 `interpolate(ts, ds, at: t)` 重采样到 65 个等间隔 t。`point(u,v) = base.point(u,v) + top(u)(1−v) + bottom(u)v + left(v)(1−u) + right(v)u`（线性查表，`lookup` 钳 t 到 [0,1]，`i = min(n−2, Int(f))`）。角点修正项省略 | W + E: `sidesCurved`、`corners`（fx02 的上下边；fx04 的右边） |
| `interpolate(ts, ds, t)` | | 按 ts 升序重排；`t ≤ 首` 取首、`≥ 末` 取末；否则找 `st[k+1] ≥ t` 的第一段线性插值；段长 ≤ 1e-12 时 a=0 | 无 |
| `warpPage(img, map, outW, outH, sourceScale, meshStep=8)` | → RGBImage | **先在粗网格上求映射**：节点 (i,j) 对应输出坐标 (i·8, j·8)，即 `u = i·8/outW, v = j·8/outH`，网格 `gw = outW/8 + 2`，`gh = outH/8 + 2`（整数除法）；最后几列/行的 u、v 会**超过 1**，映射必须能外推（`QuadMap` 的单应外推；`lookup` 钳 t），**别把 u、v 钳到 1**。网格坐标存 Float。逐输出像素：`k = sourceScale > 1.25 ? Int(ceil(sourceScale)) : 1`，取 k×k 个子样本平均；子样本位置 `ox = x + (sx+0.5)/k`，网格坐标 `ox/8`，`i = min(gw−2, Int(fx))`，网格内双线性插值 px、py，再用 `sample(px, py)` 三个通道取样。全部 Float | W、E: `outputSize` |
| `mappedSize(map, samples=32)` | → (w,h) | 上、下边折线长度平均为宽，左、右边平均为高 | E: `outputSize`（间接） |

注意：`sourceScale` 其实等于 `1/s`，`s = min(1, maxLong/max(w,h))`，所以只有映射出的页面长边 > 3000 像素才会 > 1（大于 1.25 才超采样）。四个对拍样例都没有走超采样这条路，见第 5 节。

### 3.4 ScanFeatures.swift：分析用特征图（工作在分析图或工作图上）

| 项 | 内容 | 对拍 |
|---|---|---|
| `FeatureMaps(img)` | `L0 = luma`；`y0 = (r+g)/2 − b`；`a0 = r − g`。**T** = `boxMean(∣L0 − gaussianBlur(L0, 2)∣, 3)`；**L/Y/A** = 各自 `gaussianBlur(·, 1.2)`；梯度：`sobel(L)` 和 `sobel(2·Y)`，逐像素比较 `ml = ∣∇L∣²` 与 `mc = ∣∇(2Y)∣²`，**`ml ≥ mc` 取亮度的**，否则取颜色的（gx、gy、mag 一起换，mag 是 `sqrt`）；**背景统计**（用未平滑的 L0、y0、a0）：`bL = boxMean(L0, 3)`，`bS = sqrt(max(0, boxMean(L0², 3) − bL²))`，`bY = boxMean(y0, 3)`，`bA = boxMean(a0, 3)` | 无直接样例；E: `hasBackground`、`method` 等间接 |
| `distance(a,b)` | `1·∣ΔL∣ + 2·∣ΔY∣ + 2·∣ΔA∣ + 1.5·∣ΔT∣`（Float，按此顺序加） | |
| `bgDistance(a,b)` | `∣ΔbL∣ + 1.2·∣ΔbS∣ + 2·∣ΔbY∣ + 2·∣ΔbA∣` | |
| `isSkin(x,y)` | `A > 28 && Y > 30 && 60 < L < 235`，用平滑后的 L/Y/A；`skinEnabled == false` 时恒 false | E: `skinBackground`（fx03 为 true） |

### 3.5 ScanDetect.swift 与 ScanSegment.swift：找页面

`detectPage(work, params)`（ScanDetect.swift:656）的步骤（所有坐标最后都是**工作图像素**）：

1. `(aw, ah) = fitLongSide(work, 480)`；`small = areaResize(work → aw×ah)`；`fa = FeatureMaps(small)`；`bg = BackgroundModel(fa)`；`bg.skinBackground` 为真则把 `fa.skinEnabled = false`（**掩膜已经在 `BackgroundModel` 里按旧状态建好，不重建**）。
2. 比例 `s = work.width / aw`（只用宽度比，高度不另算）。
3. 主路径 `regionDetect`（`bg.hasBackground` 且前景 ≥ 12% 画面时返回非 nil）：
   `models = fitRegionSides(region, fa).map { $0.scaled(s) }`，`coarse = region.quad.scaled(s)`，`score = foregroundFraction`。
4. 否则退回 `coarseDetect`（直线法，`method = "lines"`）：粗四边形 ×s，四条边 `SideModel`（直线，法向指向页内）。
5. 两路都没有 → 返回 nil。
6. 精修：`fw = FeatureMaps(work)`（同样按 `skinBackground` 关皮肤）；搜索半径 `R = region ? 0.008·diag : 0.012·diag`（diag 是**工作图**对角线）；每条边：贴画面边框的不精修；否则 `refineAlongModel` 取点，点数 < 8 保留粗模型，否则 `fitSide(allowCurve: true, total: 48)`。
7. 四角 = 相邻两边 `intersectSides`；**角点护栏**：离粗角超过 `0.25·diag` 就退回粗角。顺序：tl = 边 3(left)×边 0(top)，tr = 0×1，br = 1×2，bl = 2×3。
8. 输出 `PageDetection`：`quad`（工作图像素，照片方位）、四条 `SideFit`、`coarse`、`method`、`gutterSide`、`analysisSize` 等。

分析图上的粗找函数：

| 函数 | 输入 → 输出 | 要点和参数 | 对拍 |
|---|---|---|---|
| `BackgroundModel(f)`（ScanDetect.swift:152） | FeatureMaps → modes、paper、skinBackground、mask | 见第 4 节“k-means”。步骤：① `lq = percentile255(L, 0.7)`；纸色候选 = `T < 3 && L ≥ lq` 的像素，点数 > 50 才用，纸色 = (L 中位, Y 中位, A 中位)（用 `percentile(…, 0.5)`），否则默认 `(220, 25, 12)`；② 边框带宽 `band = max(4, Int(0.04·min(w,h)))`；只看 `(x+y)%2 == 0` 的像素；③ 先数一遍肤色像素，≥ 35% → `skinBackground = true`；④ 再收集“不像纸”的像素：`dPaper = ∣bL − paper.L∣ + 2∣bY − paper.Y∣ + 2∣bA − paper.A∣ + 1.2·bS`，`< 45` 的丢掉，`!skinBackground && isSkin` 的也丢；⑤ 候选数 `< max(30, ringTotal/10)`（整数除）→ 没背景（`modes` 空）；⑥ k-means（k=3）；⑦ 过滤：类大小 `< 0.12·ringTotal` 丢；`p80 = percentile(类内 bgDistance, 0.8) > 55` 丢；半径 `r = min(50, max(20, 1.2·p80))`；`chroma = 2∣c.Y − paper.Y∣ + 2∣c.A − paper.A∣ < 30 && c.L > 90` 丢；⑧ `buildMask`：像背景且与画面边框 4 连通的像素（`like` = `!(skinOn && isSkin) && isBackground`，`skinOn = !skinBackground`） | E: `hasBackground`、`skinBackground` |
| `houghLines(f, bg, params)`（:81） | → [CandidateLine]（横组 + 竖组） | 见第 4 节“霍夫”。阈值 `thr = max(4, percentile(mag, 0.85))`；只在 `3 ..< w−3`、`3 ..< h−3` 内投票；先做沿梯度方向的局部最大检查（取样点 `(x+0.5 ± gxv, y+0.5 ± gyv)`，`m < m1 ∣∣ m < m2` 不投）；权重 `min(m, 25)`，一侧是背景一侧不是 ×3（探针距离 5 像素）；每点投 `k0−3…k0+3`（`voteSpreadDeg=3`）共 7 个角度，每个角度单独算 ρ；NMS ±3° × ±4 个 ρ 格，要 ≥ 最大值的 8%；每组最多 `linesPerGroup=16` 条 | 无；间接：E: `gutterSide`（切书缝要用） |
| `makeProfile(line, f, bg, params)`（:284） | 一条候选直线 → 前缀和 | 沿线每 2 像素一点；每点在法向 ±3 像素（7 个偏移）取 `distance(feature(内侧 3 px), feature(外侧 3 px))` 最大值，`≥ 30` 记“有边”；跳过画面边 1 像素内和手指；另外记法向 ±8 像素处是不是背景 | 无 |
| `coarseDetect(f, params)`（:339） | → CoarseResult? | 枚举“两横两竖”（候选直线 + 四条画面边框）；约束：上下边在 x=w/2 处的间距 ≥ 0.25h，左右边在 y=h/2 处的间距 ≥ 0.25w，两条的夹角 ≤ 0.6 弧度，画面边框边最多 2 条，凸、最小内角 ≥ 55°、角在画面外扩 15% 内、面积 ≥ 12% 画面；取 `scoreQuad` 最高（严格 `>`，并列取先枚举到的：i→j→k→m） | E: `method`（只有无背景或前景太少时才走它；四个样例都是 "region"） |
| `scoreQuad`（:394） | → CoarseResult | 边支持率、外延惩罚、面积奖励，见文件内注释。`score = Σ sides/4 − 0.5·ext + 0.35·areaFrac`。常量：`supportThreshold=30`、`probe=3`、`extensionFraction=0.12`、`borderUnknown=0.2`、`regular = E·(0.3+0.7·outerBg)·(1−0.7·innerBg)`、书缝 `E·(1−outerBg)·(1−innerBg)·0.75`、没背景 `E·0.65` | 无 |
| `regionDetect(f, bg, params)`（ScanSegment.swift:233） | → RegionResult? | ① `fg = (bg.mask == 0 && !isSkin)`，`largestComponent`（4 连通）；② `fgCount < 0.12·w·h` → nil；③ 切书缝最多 2 刀：每刀先取前景轮廓凸包 → `maxAreaQuad` → `orderClockwise` 得主方向 axes，再对每条霍夫候选线调 `gutterScore`，取得分最高（严格 `>`，初值 0）的切掉，再取最大连通块；已切过的相近线（夹角 < 0.05 且 ρ 差 < 6）跳过；④ 初始四角 = 去掉手指邻近点后轮廓凸包的最大面积四边形，`orderClockwise`；⑤ 边是否贴画面边框：两端都在边框 3 像素内且在同一条边框上；⑥ `gutterSide`：和第一刀平行（< 10°）、两端离该线距离之和最小的边；距离和 > `0.1·(w+h)` 就当没有 | E: `method`、`gutterSide`、`coarseCorners`（= `region.quad.scaled(s)`，用它可单独验证到“初始四角”为止） |
| `gutterScore`（:148） | → (得分, keepPlus) | 条件（全部以**代码**为准）：线方向和主方向之一夹角 ≤ 15°；切下较小一侧占前景 **≥ 2% 且 ≤ 25%**；沿线（前景内）每 2 像素一点，在法向 ±3 偏移里取 `distance` 最大值，`≥ 30` 或“暗谷”`≥ 18` 算有边；参与点数 ≥ 15；支持率 ≥ **0.65**；切下的那块贴画面边框的像素数 ≥ `0.3·span`；线在前景里的两个端点至少一个有 `endKink`、且（kink 数 + 贴边端点数）≥ 2。得分 `support·(0.7 + 0.3·(1 − small/total))` | 无（四个样例 `gutterSide` 都是 −1，**没覆盖切书缝分支**） |
| `endKink`（:211） | → Bool | 端点 e 附近半径 `r = 0.18·span` 内，离线 `[0.03·span, r]` 的轮廓点，按“保留一侧 / 另一侧”分两组（各 ≥ 5 / ≥ 4 点），各做 `robustFitLine(c: 2)`；夹角 > 12°，或另一侧点到主侧直线的中位距离 > `max(4, 0.03·span)` 算拐 | 无 |
| `labelComponents` | 4 连通 | `lab` 与大小；块号按栅格扫描首个像素的先后 | 无 |
| `convexHull` | Andrew 单调链 | 点先按 (x, y) 升序；弹出条件 `cross ≤ 0`（共线点去掉）；结果 `lower.dropLast() + upper.dropLast()` | 无 |
| `maxAreaQuad(hull)` | → 4 点? | 顶点 < 4 → nil；> 48 个时按周长等距抽到 48 个；四重循环取面积最大（严格 `>`，并列取先出现的），输出按 i<j<k<l 的下标顺序 | 间接：E: `coarseCorners` |
| `boundaryPoints` | | 掩膜内且 4 邻域有掩膜外的像素（画面边上的像素也算，并标记 `onBorder`；`nearSkin` = 5×5 内有肤色）；栅格顺序 | 无 |
| `fitRegionSides(r, f)`（:296） | → 4 个 SideModel | 轮廓点（去 onBorder、nearSkin）归到最近的粗边；丢掉 `t < 0.06 \|\| t > 0.94` 的和离边 `> 0.08·边长` 的；贴边框或点数 < 8 的边不拟合；其余 `fitSide(total: max(8, Int(边长)), allowCurve: true)` | E: `sidesCurved`、`corners` |
| `refineAlongModel(f, m, R, params)`（:612） | → [(t, 点)] | 48 个 t（`0.03 + 0.94·i/47`）；在模型点沿法向 ±R、步长 0.5（**累加 `s += 0.5`**）取 `distance(内 4 px, 外 4 px)`，暗谷 `max(c, valley·1.6)`；离模型远轻微扣分 `×(1 − 0.3·∣s∣/R)`；最大值 `< 30` 弃；抛物线亚像素 `bs += 0.5·(y0−y2)/(y0−2y1+y2)·0.5`（∣分母∣ > 1e-6） | 间接：E: `corners` |
| `fitSide(pts, a, b, n, total, allowCurve)`（:525） | → SideModel | 点 → (t, 偏移)；点数 < 6 → 直线 0 系数；`irls(1)`：先无权拟合，再 6 轮 Tukey（**c=3 像素**）；支持率 = 权 > 0 的点数 / total；点数 ≥ 12 才试二次：`bow = ∣c2∣/4 > 1.5 && rms2 < 0.8·rms1` 才算弯边 | E: `sidesCurved` |
| `intersectSides(s1, s2, guess)`（:565） | → Pt | 两条边在 t ∈ [−0.25, 1.25] 上各采 61 点成折线（60 段），两层循环求线段交点，取离 guess 最近的（严格 `<`，并列取先出现的）；一个都没有就用两端点连线的直线交点；再不行用 guess | E: `corners` |
| `sideCurve(s, p0, p1, 24)` | → EdgeCurve | 直边返回 `[p0, p1]`；弯边 25 个点 | E: `sidesCurved` |
| `detectPage` | | 见上 | E: `corners`（≤ 2 px）、`coarseCorners`、`method`、`skinBackground`、`hasBackground`、`gutterSide`、`analysisSize` |
| `snapQuadToEdges(work, quad, searchFraction=0.03)`（:768） | 外部四角（工作图坐标、照片方位）→ `SnapResult(quad, support[4], border[4], verified)` | 每条边：贴边框（两端离边框 < `0.02·min(w,h)`）不动；其余 `refineAlongModel(R = 0.03·diag)` + `fitSide`（点数 < 8 保留原边，支持率记 点数/48）；护栏 0.1·diag；`verified` = 凸 && 面积 ≥ 15% && 最小内角 ≥ 40° && 不贴边的边支持率 ≥ 0.35。这个函数没用 `BackgroundModel`，皮肤判定始终开 | 无 |
| `refineSidePoints`（:470） | | **没有调用者**（旧版精修），不用移植 | |
| `debugScore` | | 只用于评测，不用移植 | |

### 3.6 ScanFlatten.swift：柱面展平（B 档）

| 函数 | 输入 → 输出 | 要点和参数 | 对拍 |
|---|---|---|---|
| `focalPixels(w, h, focal35)` | → Double | `(focal35 ?? 26) / 43.27 · hypot(w, h)`（原图尺寸） | 无（四个样例 `focal35 = nil`，即 26） |
| `CylinderMap(base, axis, focal, center, samples=129)` | → PageMap | 每个参数 t 取母线两端（axis 0：`base(t,0)`、`base(t,1)`；axis 1：`base(0,t)`、`base(1,t)`），`hs` = 母线长，`ms` = 中点；`href = max(hs)`；三维点 `Z = href / max(1e-6, h)`，`X = (m − c)·Z/focal`；弧长累加 `s`；`S = s 末项`；`H = href/focal`；`aspect = axis==0 ? S/H : H/S`；再建“等弧长 → 原参数”反查表（线性插值，`while k < n−2 && s[k+1] < target`）。`point(u,v)`：axis 0 用 `base(lookup(u), v)`，axis 1 用 `base(u, lookup(v))` | E: `flattened`（fx02 为 true）、`outputSize`；W |

### 3.7 ScanEnhance.swift：光照与增强

| 函数 | 输入 → 输出 | 要点和参数 | 对拍 |
|---|---|---|---|
| `estimatePaperWhite(L, params)` | 亮度 → (纸白曲面, global) | `cell = max(4, max(w,h)/48)`（整数除）；`gw = ceil(w/cell)`；每格直方图（`Int(max(0, min(255, L)))` 截断）取第 90 百分位：`target = Int(Float(n)*0.9)`，第一个 `acc > target` 的格号，没有则 255；`global = percentile(cand, 0.75)`；无效格 = `cand < 0.55·global`；用 8 邻有效格平均填补（**每轮从上一轮的 grid/valid 读，写入新数组，即 Jacobi 式**），最多 `gw+gh` 轮，仍无效的填 global；3×3 中值（边界钳）；`gaussianBlur(σ=1.2)` 在格子平面上；双线性放大：`smooth.sample((x+0.5)/cell, (y+0.5)/cell)`，`max(1, ·)`。返回的 `global` 是 75 百分位，写入 `EnhanceInfo.paperLevel` | F: `estimatePaperWhite_64x48`（`level`=223 和第 24 行 64 个值；生成方式见 `Fixtures.swift`：`200 + x·0.5 − ((x/8 + y/8)%3==0 && x%8<2 ? 150 : 0)`） |
| `enhancePage(img, params)` | → (RGBImage, EnhanceInfo) | ① `k = 245 / W` 三通道同乘；② 去黄（`neutralizePaper`）：每 3 个像素取一个，归一后亮度 ∈ [225, 270] 的，点数 > 200 才做；RGB 各取 `percentile(·, 0.5)`，增益 `ml/max(1,m·)` 三通道各乘；③ 判灰度：每 2 个像素取一个，`max−min > 28 && (max−min)/max(1,max) > 0.15` 算彩色；`colorFraction = colorful / max(1, n/2)`；`isGray = colorFraction < 0.01`；④ 色调：`bp = min(60, percentile255(每 5 个像素的亮度, 0.005))`；曲线 `t = clamp((v−bp)/(245−bp), 0, 1.08)`，`t ≥ 1 → 255`，否则 `255·(0.5t + 0.5·t²(3−2t))`；LUT 300 项（整数输入 0…299）+ 线性插值（输入钳到 [0, 298.999]）；灰度：三通道都设成 LUT(亮度)；彩色：`k = LUT(l)/l`（`l = max(1, 亮度)`）三通道同乘；⑤ 锐化：对此时亮度（**未钳制**）做 `gaussianBlur(σ=1.0)`，`d = 0.5·(L − blur)` 三通道同加，再钳 0–255；⑥ 裁边：`tx = Int((w·0.006).rounded())`、`ty` 同理，裁成 `(w−2tx) × (h−2ty)` | E: `paperLevel`、`blackPoint`、`isGray`、`colorFraction`、`shadingRange`（= 每 7 个像素取一个的纸白曲面 2% / 98% 百分位之比）；O、`outputSize` |

### 3.8 ScanQuality.swift

| 函数 | 输入 → 输出 | 要点和参数 | 对拍 |
|---|---|---|---|
| `assessQuality(L)` | 亮度 → `QualityReport` | 拉普拉斯 `∣4c − 四邻∣`，x、y 都从 1 起每 2 个取一个；`white = percentile255(L, 0.9)`，`black = percentile255(L, 0.03)`；`sharpness = percentile(lap, 0.9) / max(10, white − black)`；`blurry = sharpness < 0.05`；`dark = white < 90`；反光：从 (2,2) 起每 2 个像素取一个，`L ≥ 250` 且 5×5 内都 `≥ 245` 计数，`glareFraction = 计数 / max(1, (w/2)·(h/2))`，`glare = > 0.015` | 无 |
| `findSpreadSplit(L, minAspect=1.15)` | → (x, depth)? | `w < h·1.15` 返回 nil。**只要是宽页就一定返回非 nil**（谷够深 ≥ 6 在谷底切，否则在 `w/2` 切）。每列取 `y ∈ [h/10, h−h/10)` 每 2 行的均值，分母是 `Float((y1−y0+1)/2)`（整数除，和实际点数可能差 1，照抄）；`gaussianBlur(Plane(w,1), σ = Float(w)·0.004)`；`off = max(2, Int(w·0.03))`；在 `[Int(w·0.38), Int(w·0.62))` 找 `min(左, 右) − 中` 最大（严格 `>`，初值 0） | 无（四个样例转正后都是竖页，不触发） |

### 3.9 ScanTextOrient.swift 与 ScanPipeline.swift：判方向

| 函数 | 输入 → 输出 | 要点和参数 | 对拍 |
|---|---|---|---|
| `restackVerticalText(page, longSide=1600, maxColumns=40)` | → `RestackResult(image 灰度 Plane, columns)` | 完整步骤见文件头注释，关键数：`L = areaResize(luma)`；`W = estimatePaperWhite(L)`；`black = percentile(L, 0.01)`（全排序版）；`ink = L < W − 0.4·max(0, W−black)`；`bright = L > 0.8·W`；ink 做 **8 连通**标记，取外接框；亮像素积分图用 **Int32**；6 个字号比例 `[0.008, 0.012, 0.018, 0.027, 0.04, 0.06]`×`max(w,h)`；字块条件 `max(bw,bh) ≥ 0.3m && bw ≤ 1.3m && bh ≤ 1.3m`，不足 3 个跳过；膨胀 `dv = max(2, Int(0.6m))`、`dh = max(1, Int(0.15m))`；膨胀后 **4 连通**标记；列条件 `ch ≥ 2.2cw && ch ≥ 2.5m && 0.45m ≤ cw ≤ 1.6m`，外扩 `Int(0.5m)` 后亮比例 ≥ 0.5；与已有列有重叠（两轴相交长度都 > 0）时保留更长的；最后按 `高/字高` 降序（`sort`，并列次序见第 4 节）取前 40；字格 `cellH=48`、`gap=8`；每格缩放后贴到行图；行与行间隔 `cellH` | 无（没有样例；**识字依赖这步的输出，细节出错会让方向判断整体偏**） |
| `orientationEvidence(page, restack, direct, read)` | → (up, down, columns) | `restack` 时先重排，有列才 `read` 重排图；`direct` 时再 `read(areaResize(luma, fitLongSide 1600))`；每条观测 `dirX > 0` 计入 up、`< 0` 计入 down，权重 `kana + 0.6·kanji`，`dirX == 0` 不计 | 无 |
| `decideOrientation(page, fallback, read)`（ScanPipeline.swift:56） | → `OrientationDecision(quarters, scores[4], confident)` | `a = page.width > page.height ? 1 : 0`；`pa = rotate90(page, a)`。① 只用重排证据 `e0`：`max ≥ 6` 且 `≥ 3·min` → 定了（up 大取 a，down 大取 (a+2)%4，confident=true）；② 再加整页直读 `ed`，合并后 `hi ≥ 3 && hi ≥ 3·lo` → 定了（confident = hi ≥ 6）；③ 否则试 `b = (a+1)%4`，证据 ×0.6，四个方向取分最高（`bestQ` 从 0 开始，严格 `>` 更新，并列取小的）；最高分 < 3 → 返回 `fallback`、confident=false；否则 `confident = 最高 ≥ 6 && 最高 ≥ 2·第二` | 无（四个样例用 `orientationOverride` 绕过了它，`read` 是空闭包） |
| `outputSize(map, cylinder, maxLong)`（:98） | → (outW, outH, sourceScale) | `(w,h) = mappedSize(map)`；有柱面时：`href` = 64 等分处母线最长者，axis 0：`h = href, w = href·aspect`；axis 1：`w = href, h = href/aspect`；`s = min(1, maxLong / max(w,h))`；输出 `max(16, Int((w·s).rounded()))`、同理 h，第三项 `1/s` | E: `outputSize`（注意是**增强裁边后**的尺寸，比 W 小） |
| `scanPhoto` | | 见第 1 节 | W、O、E 全部 |

---

## 4. 浮点和实现坑（照代码实际写法）

### 4.1 取整

- Swift `Double/Float.rounded()` 是**四舍五入、.5 远离零**。Kotlin 的 `kotlin.math.round()` 是**四舍六入五成双**，**不能用**。正数用 `floor(x + 0.5f)` 或 `roundToInt()`（`Math.round`，.5 向上）；负数 .5 的情形两者不同，本代码里只有 `LineProfile.index`（后面还有 `max(0, …)`）和霍夫 `bin`（后面还有 `bin >= 0` 判断）会碰到，影响可忽略，但仍建议写成和 Swift 一样的“远离零”。
- `Int(x)` 是**截断**（向零），Kotlin `toInt()` 同。别换成 `floor`：`bgAt`、`Int(q.x)` 这类对 (−1, 0) 区间的值得 0。`Int(Float(n−1)*q)`（`percentile255`）也是截断。
- `percentile` 用 `rounded()`，`percentile255` 用截断：两个函数下标取法**不一样**。
- `Int(Double(sortedL.count − 1) * q)`（k-means 初值）是 **Double** 乘法再截断，不是 Float。
- `Int(a.rounded(.down))`、`Int((3σ).rounded(.up))`、`Int(sqrt(…).rounded(.up))`：floor / ceil。

### 4.2 Float 与 Double 混用的地方

- 像素平面、特征图、`sample` 的坐标参数、`percentile` 的 `q`（`Float`）都是 Float。**Kotlin 里字面量要写 `0.85f`**，`Float(n−1) * q` 要在 Float 里乘；用 Double 乘再转会让 `.rounded()` 在 .5 附近翻转。
- 几何、`Line`、`Pt`、`Homography`、`SideModel`、`Quad`、拟合、`LineProfile`、`CylinderMap`、Hough 的 `cosT/sinT/rho`：Double。
- 交界处（都在源码里，逐个照写）：
  - `areaWeights`：位置和重叠用 Double，**权重存成 Float**。
  - `boxMean`：积分图是 `Double`，每个值先转 Double 再累加；输出 `Float(s / Double(count))`。
  - `houghLines`：`gxv, gyv` 是 Float（`f.gx / m`）；`atan2(Double(gyv), Double(gxv))`；`wgt` 是 Float，`min(m, 25)`；`acc` 是 Float 数组；取样点 `Float(x) + 0.5 + gxv`（**从左往右先加 0.5 再加 gxv**）；探针点 `Double(x) + 0.5 + Double(gxv)·5` 是 Double。
  - `makeProfile`、`gutterScore`、`refineAlongModel`、`snap…`：位置是 Double，进 `feature(Float(qi.x), Float(qi.y))` 时转 Float；`best`、`valley`、阈值（30、18）是 Float。
  - `refineAlongModel`：`c = distance(...)`（Float）、`valley·1.6`（Float 字面量 1.6f）、`prof[k] · Float(1 − 0.3·|s|/R)`（括号里是 Double 算完转 Float）；抛物线 `bs += Double(0.5·(y0−y2)/den)·0.5`，括号里 `y0,y1,y2,den` 全是 Float。
  - `warpPage`：网格 gx/gy 是 Float 数组（`Float(p.x)`），`inv = 1/Float(8)`、`sub = 1/Float(k)`、`norm = 1/Float(k·k)`；网格内插值和 `sample` 全 Float；`sourceScale` 是 Double，只用来定 k。
  - `enhancePage`、`estimatePaperWhite`：全 Float；`Int(Float(n)*0.9)`（**Float**）；`tx = Int((Double(w)·0.006).rounded())`（Double）。
  - `restackVerticalText`：`sc` 是 Double，取样位置 `Float(x0) + (Float(xx) + (Float(sx)+0.5)/Float(ss))/Float(sc)`，括号和除法的顺序照抄。
  - `FeatureMaps.bgDistance` 的 `1.2`、`2` 在 Float 里（`1.2f`）。
  - `DetectorParams.supportThreshold=30`、`valleyThreshold=18`、`probe=3`、`refineProbe=4`、`edgeQuantile=0.85` 是 Float；`extensionFraction=0.12`、`extensionWeight=0.5`、`areaWeight=0.35`、`borderUnknown=0.2`、`refineSearchFraction=0.012` 是 Double。
- 累加顺序会改变 Float 结果的最后几位：`gaussianBlur`（核从 −r 到 r；横向再纵向）、`areaResize`（i 升序）、霍夫 `acc`（先 y 后 x，每点 dk 从 −3 到 3）、k-means 的类中心（按 ring 顺序累加）。**循环顺序照抄**，不要为了快改成别的分块或并行归约。
- 三角函数：Swift 用系统 libm（`cos`、`sin`、`atan2`、`acos`、`expf`），Kotlin 是 `kotlin.math`（`Math.*`，Float 版本是转 Double 再转回）。末位可能差 1 ULP。`gaussianBlur` 核是归一化的，影响远小于 2 灰度；但霍夫 `bin = Int((rho + diag).rounded())` 在 .5 附近可能翻 1 格，见 4.5。
- 编译器行为：构建脚本 `build.sh` 目标是 `x86_64-apple-macosx14.0`，代码里没有显式 FMA。iOS 真机（arm64）上编译器会不会把乘加融合：**未确认**。Kotlin/JVM 不会自动融合，所以和 x86 的 Swift 结果应更接近。

### 4.3 百分位和直方图

- `percentile`（排序版）：`idx = Int((Float(n−1) * q).rounded())` 夹在 [0, n−1]；`functions.json` 里 `q0.5 → 6`（n=10：`9·0.5 = 4.5 → 5`）。偶数个数取**上**中位。
- `percentile255`（直方图版）：值先 `Int(max(0, min(255, v)))`（超过 255 的计入 255 格）；返回的是整数值（格号）；`mask:` 参数没有任何调用点传值（可不移植）。
- 用到的地方和 q：`BackgroundModel`（L 的 0.7 分位，直方图版）、`assessQuality`（0.9 和 0.03，直方图版）、`enhancePage` 的 `blackPoint`（每 5 个像素的亮度 0.005 分位，直方图版）；其余（霍夫的 `mag` 0.85 分位、纸色中位、`estimatePaperWhite` 的 0.75、每 7 个像素的 0.02/0.98、去黄的中位、restack 的黑点 0.01、`lap` 的 0.9、`endKink` 的 0.5、`p80`）全是排序版。
- `estimatePaperWhite` 每格的第 90 百分位自己用直方图写了一份（`Int(Float(n)*0.9)`，`acc > target`），和 `percentile255` 的公式略有不同（`n` 而不是 `n−1`）。

### 4.4 积分图、整数类型

- `boxMean` 的积分图是 `Double`（`(w+1)(h+1)` 个）。用 Float 会在大图上丢精度（`bS` 里用的是 L0² 的盒均值，值可达 65025）。
- `restackVerticalText` 的亮像素积分图是 `Int32`（`brightFrac` 用）。`labelComponents` 的块号是 `Int32`，大小是 `Int`。
- 霍夫累加器 `Float`，大小 `180 × (2·diag+1)`，`diag = Int(sqrt(w²+h²).rounded(.up))`。

### 4.5 k-means（`BackgroundModel`）

- 初值：把候选点的 L 排序，取 0.2、0.5、0.8 三个位置 `sortedL[Int(Double(n−1)·q)]`（Double 乘法截断），每个初始中心是**候选点里 L 最接近该值的那个点**（整个四维点；`min(by:)`，**并列取先出现的**）。
- 迭代：**固定 10 轮**，没有收敛判断。每轮先分配（`d < bd` 严格小于，初值 `Float.greatestFiniteMagnitude`，并列取小类号）、再更新中心（空类保持原中心；均值用 Float 逐点累加再除以 Float 的个数）。
- **最后一次分配用的是第 10 轮更新之前的中心，而后面算类内距离 `ds` 用的是第 10 轮更新之后的中心**。这种“错位”是代码的实际行为，要保持：每轮顺序 = 分配 → 更新；循环结束后直接用最后一次分配的 `assign` 和最终 `centers`。
- 距离是 `bgDistance`（L 1、S 1.2、Y 2、A 2）。
- k-means 之后的过滤条件见第 3.5 节。类顺序影响 `modes` 的顺序，但判背景只看“是否落进任一个 mode”，所以不影响结果；仍建议保持顺序。
- `ring` 的顺序：`y` 外层、`x` 内层，只取 `(x+y)%2 == 0` 的点。

### 4.6 连通域

- **4 连通**：`labelComponents`（`largestComponent`、`restack` 里膨胀后的列标记）、`buildMask` 的背景洪水填充（与画面边框相连）。
- **8 连通**：只有 `restackVerticalText` 里对 `ink` 的字块标记。
- `largestComponent`：`sizes.indices.max(by: <)`，**并列取先出现的**（栅格顺序里第一个像素更靠前的那块）。Kotlin `maxByOrNull` 也是取第一个最大者，但要确认块号赋值顺序一致（栅格扫描、遇到未标记的 mask 像素就新开一块）。
- 标记用显式栈，没有递归，Kotlin 也别用递归（栈溢出）。

### 4.7 Tukey 权重、拟合

- `robustFitLine(c, iterations=6)`：权 `(1 − (|d|/c)²)²`，`|d|/c ≥ 1` 为 0。`c` 的取值：`endKink` 里 **2**（像素），`functions.json` 样例 **3**。流程：无权拟合一次 → 6 轮（算权、加权拟合）。内点比例用 `|d| < c`（严格），用**最终**直线。
- `fitSide.irls`：同样的 Tukey，**c = 3.0 像素**，6 轮；初值无权拟合。返回的权 `w` 是**最后一次拟合所用的权**（由第 5 次拟合的残差算出），而不是用最终系数重算的；`rms` 和 `inl` 都用这份权，且只统计 `w > 0` 的点。
- 二次项判据：`bow = |c2|/4 > 1.5`（像素）且二次 rms `< 0.8 ×` 线性 rms，并且 `ts.count ≥ 12`。
- 参数 `t` 是点在基线 a→b 上的投影比例（`dot(p−a, d)/|d|²`），偏移是沿 n 的有向距离。
- `solveLinear` 的奇异阈值 `1e-12` 是绝对值；正规方程的条件数可能大，Double 必须；不要用 Float 的矩阵库。

### 4.8 霍夫

- 角度量化：1°（`k = 0…179`，`θ = k·π/180`，法向角，`Line(theta:rho:)`），`rho = x·cosθ + y·sinθ`，格宽 1 像素：`bin = Int((rho + diag).rounded())`，`nRho = 2·diag + 1`。
- 投票：每个边缘点投 `k0 + dk`，`dk ∈ [−3, 3]`（`voteSpreadDeg`），`k0 = Int((phi·180/π).rounded()) % 180`，其中 `phi = atan2(gyv, gxv)`，< 0 时 `+π`；每个角度各算各的 ρ，权重相同。
- 边缘点筛选：`mag ≥ max(4, percentile(mag, 0.85))`，且沿梯度方向 ±1 像素的双线性取样值都不大于自己。
- NMS：窗口 `dk ∈ [−3,3]`、`db ∈ [−4,4]`，**并列时按 (dk, db) 字典序小的获胜**：`o > v || (o == v && (dk < 0 || (dk == 0 && db < 0)))` 就否决自己。越过 0°/180° 时 `kk ± 180`，且 `bb = nRho − 1 − bb`（ρ 反号）。峰值要 ≥ `maxV·0.08`。
- 峰列表 `peaks.sort { $0.2 > $1.2 }`：并列次序依赖排序算法是否稳定（Swift 标准库文档不保证稳定，Kotlin 的 `sortedByDescending` 是稳定的）；峰值是 Float 累加和，并列概率低但不是 0。**未验证**。
- 分组：`houghLines` 里横组 = `45 ≤ k < 135`；`coarseDetect` 里却按 `|ny| ≥ |nx|` 分横竖。k=45 和 k=135 附近（`sin`、`cos` 在浮点里差一个 ULP）两处分类可能不一致。**两处各照各的写，不要统一**。
- 每组最多 16 条，两组都满了就停止扫描；返回 `horiz + vert`。

### 4.9 遍历顺序、并列（凡是“最大/最小”都要按这些顺序和严格性写）

| 位置 | 规则 |
|---|---|
| `coarseDetect` 选最佳四边形 | 循环 i→j→k→m，`score > best` 严格大于才替换，初值 −1 |
| `regionDetect` 选书缝线 | 候选顺序（横组按票数降序，再竖组），`sc > best` 严格大于，初值 0 |
| `scoreQuad` 选书缝边 | `k = 0…3`，`gutterS − regular > gain` 严格大于，初值 0 |
| `maxAreaQuad` | i<j<k<l 四重循环，`a > best` 严格大于，初值 0（全为 0 时输出 `(0,1,2,3)`） |
| `orderClockwise` | `atan2` 升序，再取 `x+y` 最小者做起点（`min(by:)`，并列取先出现的） |
| `largestComponent` | 并列取先出现的 |
| k-means 初始中心、分配 | 并列取先出现的、小类号 |
| `refineAlongModel` 取最大 | `s` 从小到大，`v > bv` 严格大于，初值 0 → 并列取**偏移最负**的 |
| `intersectSides` | i 外层、j 内层，`dd < bestD` 严格小于 |
| `gutterSide` 选择 | `k = 0…3`，`d < bestD` 严格小于 |
| `decideOrientation` 的 `bestQ` | 从 0 起，`q = 1…3` 严格大于才更新 → 并列取小的 |
| `findSpreadSplit` | `d > bestD` 严格大于，初值 0 |
| `restack` 列排序 | `cols.sort { 高/字高 降序 }`，并列次序同上“不保证稳定” |
| `interpolate` | `ts.indices.sorted { ts[$0] < ts[$1] }`，并列次序同上 |

### 4.10 其它容易写错的细节

- `warpPage` 网格节点的 (u, v) 会超过 1（见 3.3）。
- `detectPage` 的缩放比 `s = work.width / aw`，高度不另算；输出的角点、`cuts` 的 ρ 都乘这个 s。
- `SideModel.scaled(s)`：`a, b` 和 `coeffs` 乘 s，**法向 n 不变**。
- `fitRegionSides` 里 `fitSide` 的 `total = max(8, Int(边长))`，精修时 `total = 48`（`refineSamples`）；`support` 的分母不同。
- `LineProfile` 的“沿线每 2 像素一点”是 `while s <= hi { …; s += 2 }` 累加（Double），不是 `lo + i·2`；`refineAlongModel` 的 `s += 0.5` 同理。
- 画面边框当作候选边：`Line(nx:0, ny:1, rho:0)` 上、`rho: h` 下、`Line(nx:1, ny:0, rho:0)` 左、`rho: w` 右；`border` 编号 0 上、1 右、2 下、3 左。
- `scoreQuad` 的 profiles 顺序是 [top, right, bottom, left] = `[hp[i], vp[m], hp[j], vp[k]]`（i = 上，j = 下，k = 左，m = 右）。
- 注释和代码不一致（以代码为准）：`ScanDetect.swift` 文件头写“±1.2% 对角线”，代码在 region 路径用 **0.008**、lines 路径用 0.012；`ScanSegment.swift` 文件头写切下的块“占前景 2%–30%”“< 主块 0.6”，代码是 **2%–25%**；`gutterScore` 的注释写“≥ 60% 的点有边”，代码是 **0.65**；`EnhanceInfo.paperLevel` 的注释写“亮度中位”，代码是 `percentile(cand, 0.75)`。（以上四处注释已在 12-10 按代码改正；fx04 的 `note` 已重新生成，现写“这张干净的程序页仍走区域法”。）
- `enhancePage` 里 `colorFraction` 的分母是 `max(1, n/2)`（整数除），采样点数是 `ceil(n/2)`；照抄。
- 彩色路径里，增益之后、锐化之前，三通道**不钳制**，锐化用的亮度是未钳制的。灰度路径的值本来就 ≤ 255。
- `clampByte` 写 PNG 时：`UInt8(v + 0.5)`（v 已 ≥ 0、< 255）。比较输出图时 Kotlin 端也必须用同样的取整，不然整幅图会系统性差 0.5 灰度。

---

## 5. 对拍办法

### 5.1 容差（来自 `Fixtures.swift` 文件头）

- 角点：在**工作图**上 ≤ 2 像素。比较对象是 `expected.json` 的 `corners`（Swift 的输出），**不是** `truthCorners`（和 Swift 输出差 1–2.3 像素，是评测真值，不是移植目标）。四个样例的 `workSize == inputSize`，所以工作图像素就是输入像素。
- 输出图：逐像素平均绝对差 ≤ 2 灰度级（RGB 三通道一起平均）。尺寸必须先相等，再比像素。
- 以下几项**代码里没有规定容差**，是本说明的建议：基础函数的 Float 输出相对误差 ≤ 1e-5（`areaResize`、`gaussianBlur`、`boxMean`、`estimatePaperWhite`）；几何（单应、拟合）Double 相对误差 ≤ 1e-9；`coarseCorners` 差 > 0.5 像素就查前景、凸包、最大面积四边形；`outputSize`、`analysisSize`、`workSize` 必须整数相等；`method`、`gutterSide`、`flattened`、`sidesCurved`、`hasBackground`、`skinBackground`、`isGray` 必须相等；`paperLevel`、`blackPoint` 必须相等（整数值的 Float）；`colorFraction`、`shadingRange` 建议 ≤ 1e-3。

### 5.2 建议移植顺序

1. **基础函数对 `functions.json`**（每项一个单元测试）：`areaResize`、`gaussianBlur`、`boxMean`、`percentile`、`rotate90`、双线性取样、`Homography.from/apply`、`robustFitLine`、`estimatePaperWhite`。过不了就不往下走。
   没有现成样例的基础函数（`sobel`、`percentile255`、`polyFit`、`solveLinear`、`bilinearResize`、`luma`）：自己手算一两个小例子，或者让 Mac 端加几项再生成 `functions.json`。**这次没改 Swift 端，也没生成新样例**。
2. **特征与分割**（无直接样例，借 `expected.json`）：先对 `analysisSize`、`hasBackground`、`skinBackground`（fx03 应为 true），再对 `method`、`gutterSide`、`coarseCorners`。`coarseCorners` 对不上 → 往前查 `FeatureMaps`、`BackgroundModel` 的 k-means、前景连通块、凸包。
3. **精修与展平**：`sidesCurved`、`corners`（≤ 2 像素）、`flattened`、`outputSize`。
4. **整链先比 `expected-warp.png`**（矫正 + 转正、未增强）：fx01–fx04 全部用 `orientationOverride`（`orientationQuarters` 分别是 1、0、2、3），所以不需要识字。比大小、再比平均绝对差。
5. **再比 `expected-output.png`**（增强 + 裁边）：先比 `paperLevel`、`blackPoint`、`isGray`、`colorFraction`、`shadingRange`，再比像素。`expected-warp.png` 没过就别看 output。
6. 方向判断和重排（`restackVerticalText`、`decideOrientation`）：样例里没有。用假的 `read`（返回写死的 `TextObservation` 列表）自己写几个测试覆盖 `decideOrientation` 的三条分支；重排的输出图让 Mac 端用 `scan restacktest <图>` 出一张（写到 `scan-eval/work/dbg/rs-*`）再对比，**这一步没有自动样例**。

### 5.3 PNG 解码

- 样例 PNG 是 8 位 RGB（无 alpha），带 `sRGB` 和 `eXIf` 块；`eXIf` 里只有 ColorSpace=1 和像素宽高，**没有 Orientation**（已核对 fx01 的 `input.png`）。所以安卓端解码**不要转方向、不要做色彩管理**。
- 要无损、sRGB 直读：`BitmapFactory.Options`：`inPreferredConfig = ARGB_8888`，`inScaled = false`，不设 `inSampleSize`，API 26+ 设 `inPreferredColorSpace = ColorSpace.get(SRGB)`；然后 `getPixels` 取 ARGB_8888 的 R、G、B 当 0–255 的 Float。不要经过 `ImageDecoder` 的自动缩放或色彩转换，不要经过 `Bitmap.createScaledBitmap`。
- 写出对拍用的 PNG 同样不要有色彩转换；比较时直接比 8 位值。
- 参考端读真实照片的做法（`tool/IO.swift: loadRGBA`）：按 EXIF 方向转正、保持原尺寸、画进 sRGB 的 8 位 RGBA、`interpolationQuality = .none`。安卓端读 JPEG 时同样要按 EXIF 转正（`ExifInterface`）、原尺寸解码（`areaResize` 要从全分辨率来，不要用 `inSampleSize` 预缩）。EXIF 35mm 等效焦距：Swift 读 `kCGImagePropertyExifFocalLenIn35mmFilm`，安卓对应 `ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM`。
- JPEG 解码器不同（Apple ImageIO vs libjpeg-turbo）会有 ±1–2 灰度的差；样例都是 PNG，所以 JPEG 路径**没有对拍**。

### 5.4 样例没覆盖到的地方（别以为对上了就全对）

- 四个样例的 `workSize == inputSize`（输入 1200×900 或 900×1200，长边 ≤ 1600）：**工作图缩放这一步没被检验**；只有“工作图 → 分析图”那次 `areaResize` 被检验。
- 输出页面长边都 < 3000：`warpPage` 的 k×k 超采样（`sourceScale > 1.25`）**没走到**。
- `gutterSide` 全是 −1：书缝切割（`gutterScore`、`endKink`）**没走到**。
- `method` 全是 `"region"`：直线法 `coarseDetect`、`scoreQuad`、`LineProfile`、`borderSupport` **没走到**（`houghLines` 在 region 路径里只给切书缝提供候选线，所以它的输出只在 `gutterSide ≠ −1` 时才影响结果，样例没覆盖）。
- 没有跨页（`findSpreadSplit` 全 nil）、没有 `assessQuality` 的期望值、没有识字相关（`read` 是空闭包）。
- `snapQuadToEdges` 没有样例。
- 四个样例都是灰度输出（`isGray = true`）：彩色路径（`isGray = false`）没走到。fx03 的 `colorFraction = 0.0078`，离 1% 的阈值不远。

---

## 6. 没验证的

1. **ML Kit 行方向**：没试过 ML Kit 在倒置横行、重排横行上的行为（能不能读出、`cornerPoints` / `angle` 能不能当 `dirX` 用、置信度会不会像 Vision 那样掉到 0.5 左右）。`decideOrientation` 的阈值（3、6、3 倍、0.6 折、2 倍）都是按 Vision 的结果定的，换了识字器可能要重定。没有“方向判错”的安卓数据。
2. **安卓上的耗时**：一张都没在安卓上跑过。Mac 上第 3 轮（`rounds/round-3/metrics.md`）平均每张 2928 ms、最长 4816 ms（含 Vision 判方向）。Kotlin 版的耗时、内存（1600×1200 的 FeatureMaps 约 11 个 Float 平面，每个 7.7 MB；3000 像素输出的三个 Float 平面）都未知，没评估过 OOM。
3. **Kotlin 的浮点差会不会让 k-means 或霍夫选到不同的候选**：没验证。可疑点：霍夫的 ρ 量化（`rounded()` 在 .5 附近）、霍夫峰并列、k-means 初值（`ring.min` 并列）和固定 10 轮后的类边界、`percentile` 的 `.5` 取整、`isSkin` / 背景阈值边界的像素（`T < 3`、`dPaper < 45`）。只要这些边界像素在样例里没出现，对拍就看不出；真实照片可能出现。建议同时用 `scan-eval/photos-user`（不进仓库）按 `rounds/round-3/metrics.json` 里每张的 `cornerErr`、`method` 做对照，分歧大的张再逐步排查。
4. **Swift `sort` 稳定性**：几处并列次序依赖排序（霍夫峰、restack 列、`interpolate`）。文档不保证稳定，实际行为未在本任务里验证。
5. **iOS arm64 与 x86_64 的浮点是否逐位一致**：未确认（评测程序是 x86_64 编译的）。
6. 这份说明没有对着 Swift 实际运行一遍：**没有编译、没有运行任何程序**，所有数字取自源码和 `fixtures/` 里的现有文件。第 3 节有些“要点”是我读代码归纳的，移植时发现和源码不符，以源码为准，并回来改这份说明。
7. `restackVerticalText` 的整体行为（列检测、字格切分的边界情形）没有样例，移植后的输出图只能目测对照。
8. 真实手机照片的整条链路（含 EXIF 焦距、JPEG 解码、`read` 的识字）在安卓上没有任何数据；本说明的对拍只保证“同样的输入像素、同样的方向”下输出一致。

---

## 7. 第 4–6 轮新增：深度展平、白边填色、书沟一维增益、批内长宽比

对象：`ScanUVDoc.swift`、`ScanTrim.swift`（新），`ScanPipeline.swift`、`ScanEnhance.swift`、`ScanDetect.swift`（有改动）。现在共 13 个 Swift 文件。
对拍样例：`functions-r5.json` 和 `r5-page.png`，由 `tool/FixturesR5.swift` 生成（`bin/scan fixtures-r5`）。
写法同前：只写代码里有的；行号不再列，函数名为准；没核对的标“待核对”。

**和前面章节的关系**：本章覆盖旧说明里这几处，冲突时以本章和源码为准。
- 1.1 的第 3–9 步：现在先过 `localPageMap`，多了深度展平分支、白边填色（书沟侧小裁试过，默认关）。
- 3.7 `enhancePage`：第 ① 步多乘了一维增益；第 ③ 步判灰度改了（见 7.5）。
- **旧样例已重新生成**：`fx01…fx04` 和 `functions.json` 在 12-10 07:27 用第 6 轮代码（白边填色、书沟一维增益、新的判灰度规则都在内，不带模型）重新生成，四个场景角误差仍 ≤ 2.3 像素。
- 3.1 说 `bilinearResize` 可不移植、`areaResize` 只用于缩小：新样例两处用到它们的另一面，见 7.3、7.7。

### 7.1 新处理链

顺序（`scanPhoto`）：

1. 工作图、`detectPage`：不变。
2. 本地映射 `localPageMap(src, det, workScale s, options)` → `(PageMap, CylinderMap?)`。就是旧第 3、4 步抽成的函数：有检测就是 `ScaledMap(pageMap(), s)`，没有就整张图内收 2%；弯得够就柱面展平。
3. 小图判方向：不变（`outputSize(maxLong: 1600)`，工作图取样，`decideOrientation`）。得到 `quarters`。
4. 本地输出尺寸 `(fw, fh, sc) = outputSize(map, cylinder, maxLong: 3000)`；本地长宽比 `aspectEst`：`quarters` 为偶数取 `fw/fh`，奇数取 `fh/fw`（转正后 宽/高）。
5. 深度展平（条件：传了模型、`deepFlatten`、`det != nil`，三个都要）：
   - `rect = uvCropRect(det.quad.scaled(s), 原图宽, 原图高, cropMargin)`：外扩 5% 裁块（`quad` 是工作图像素，乘 `s` 回原图像素）。
   - `block = rotate90(crop(src, rect), quarters)`：裁块顺时针转 `quarters` 次，让页面竖着、字头朝上。
   - （实验，默认关）`maskCropBackground` 且 `mainMask` 非空：`uvMaskBlock`。
   - `model(uvModelInput(block))` 返回 `g`；`g.count == 2·45·31` 才继续；`GridMap(g, rect, quarters)`；`uvGridSane` 为真才采用（`deepMap`）。
6. 重采样：
   - 有 `deepMap`：（默认关）`growCutOff` 外推；长宽比 `aspect = (aspectEst < 1.1 且没被外推) ? (options.pageAspect ?? aspectEst) : aspectEst`；`long = max(fw, fh)`；`aspect ≤ 1` 时 `ow = max(16, round(long·aspect))`、`oh = Int(long)`，否则 `ow = Int(long)`、`oh = max(16, round(long/aspect))`；`page = warpPage(src, 网格映射, ow, oh, sourceScale: sc)`。**页面已经是转正的，不再 `rotate90`**；`upright` 就是这个映射。`sc` 沿用第 4 步的，不按 `ow/oh` 重算。
   - 没有 `deepMap`（没传模型、`det` 为 nil、模型返回 nil 或个数不对、`uvGridSane` 为假）：退回本地展平，即旧流程：`warpPage(src, map, fw, fh, sc)` 再 `rotate90(quarters)`，`upright = RotatedMap(map, quarters)`。这条路**不用** `pageAspect`。
7. 展平后二次裁边和白边填色（`postTrim`，默认开；两条路都走）：见 7.4、7.5。顺序：
   1. 页面缩到长边 600 的分析尺寸 `(tw, th) = fitLongSide(page, 600)`；`mainMask` 非空（只有区域法有）才有“不是本页”掩膜 `np`：`projectMask(upright, tw, th, notMain, …)`；`skinMask` 非空时再投一份 `skin`，且 `skin` 为真的格子从 `np` 里去掉（手指不作为裁边依据）。
   2. `gs` = 书沟边转到转正方位：`gutterSide ≥ 0 ? (gutterSide + quarters) % 4 : -1`。
   3. `trimFlattened(page, np, gs, trim)` 只出结果。
   4. 默认**不裁**（`gutterTrim` 第 6 轮改成 false；打开时只裁书沟一侧，见 7.2 `trimInsets`、`gutterTrim`）。裁剪框 `x0 = round(ins[3]·W)`、`x1 = W − round(ins[1]·W)`、`y0 = round(ins[0]·H)`、`y1 = H − round(ins[2]·H)`（`rounded()` 远离零，见 4.1）；`x1−x0 ≥ W/2 && y1−y0 ≥ H/2`（整数除）且有变化才裁；`upright` 包一层 `SubMap`。
   5. `fillFingers` 先用 `np` 调一次（结果丢弃），再用 `skin` 调一次；第二次的 `coversContent` 置质量提示 `fingerOverContent`，`residualFraction` 记入 `fingerArea`。两次都在改同一张 `page`，所以第二次估的纸色已经含第一次填的颜色。
8. 被画面裁掉的页（只有 `growCutOff` 开且真的外推了才有，默认不会走到）：`offFrameMask` + `fillMaskPaper`。
9. 跨页切分：不变。切出的每片映射是 `upright` 的 `SubMap`。
10. 增强：每片 `enhancePage`（带一维增益，7.5）；`pageMaps[k]` = 该片映射再包一层 `SubMap`，边距 `tx = (p.width − e.width)/2/p.width`，`ty` 同理。

批内长宽比：导入一批照片时，先对每张调 `estimatePageAspect`（7.5），把非 nil 的放进数组，`batchPageAspect` 取中位数，再作为 `options.pageAspect` 传给每张的 `scanPhoto`。评测里 `round --batch-aspect` 就是这样做的；`synth-eval` 不用（合成样本来自不同的书）。

### 7.2 `ScanOptions` 新字段：默认值和理由

| 字段 | 默认 | 含义和为什么 |
|---|---|---|
| `deepFlatten` | `true` | 有模型时走深度展平；没模型或网格不可信退回本地。 |
| `cropMargin` | `0.05` | 裁块在四角外接框外扩的比例。给 UVDoc 的是“页面加一圈背景”，它按这种图训练；只给矫正好的页，它会往里收、切掉页边（B2 接法，识字掉到 92%）。试过 10%（`--margin 0.1`），为什么仍用 5%，**待核对**（结论在 `notes/S-progress.md` 的 x-e 实验，那里只写了背景和缺失两个数）。 |
| `maskCropBackground` | `false` | 实验：裁块里主块（膨胀后）以外涂深灰再给模型。S-progress 记的结果是背景面积反而升到 4.1%，不用。 |
| `growCutOff` | `false` | 被画面裁掉的边往外长。第 5 轮：08、30、03 往书脊侧长错（主块带着邻页，背景 12%），19、27 该长的没长，净效果不好。 |
| `postTrim` | `true` | 开二次裁边的全部流程（含填色）。 |
| `trimInsets` | `false` | 是否按 `trimFlattened` 的结果四边都裁。第 5 轮：背景均值 0.98%→0.88%，切掉的页面 7.4%→8.8%（最多 18%→24.5%），得不偿失，默认不裁。 |
| `gutterTrim` | `false` | 第 6 轮试过只裁书沟一侧（背景线、邻页谷，≤4%）：背景 0.98→0.91%，切掉 7.40→7.91%，要治的 09、11 不变，关掉。 |
| `gutterTrimMax` | `0.04` | 书沟侧最多裁页面宽（高）的 4%。 |
| `trim` | `TrimParams()` | 见 7.4 的常数。 |
| `pageAspect` | `nil` | 批内长宽比（宽/高，转正后，竖页取短边/长边）。 |

打开 `gutterTrim` 时的裁法（`trimInsets == false`）：对每条边 `k`，`keep = gs ≥ 0 ? (k == gs) : ((k == 1 或 3) 且 reasons[k] == "邻页谷")`；`ins[k] = (keep 且 gutterTrim) ? min(insets[k], gutterTrimMax) : 0`。`trimInsets == true` 时用全部 `insets`，不加限制。

`ScanResult` 新字段：`pageMaps`（每页：转正后页面坐标 → 原图连续坐标，含裁边和增强裁边）、`deep`（`deepMap != nil`）、`aspectEstimate`（= `aspectEst`）、`trim`（`TrimResult?`，`postTrim` 关时 nil）、`fingerArea`（没填掉、压到画面的贴边手指面积占页面比例，= 第二次 `fillFingers` 的 `residualFraction`）。`quality.fingerOverContent` 的提示文字是“手指挡住了部分画面，建议重拍”。

### 7.3 `ScanUVDoc.swift`：逐函数

常数：`inputW = 488`，`inputH = 712`，`gridW = 31`，`gridH = 45`。`IntRect(x0, y0, w, h)`，整数。

| 函数 | 输入 → 输出 | 约定和容易错的地方 | 对拍 |
|---|---|---|---|
| `uvCropRect(quad, W, H, margin)` | 原图像素四角 → `IntRect` | 外接框 `x0..x1`、`y0..y1`；`mx = (x1−x0)·margin`，`my = (y1−y0)·margin`。左、上：`max(0, Int(floor(x0−mx)))`；右、下：`min(W, Int(ceil(x1+mx)))`（**floor / ceil，不是四舍五入**；`Int(floor)` 对负数得 −1，再被 `max(0, …)` 钳到 0）。`w = max(16, e−a)`，`h = max(16, f−b)`（用钳过的值；小于 16 时 `w`、`h` 会让矩形伸出图外，`crop` 按越界钳到边，`GridMap` 仍用这个 `w`、`h`）。 | F5: `uvCropRect`（3 例，含出界的四角） |
| `uvModelInput(img)` | `RGBImage` → `[Float]`，共 3·712·488 = 1 042 368 个 | 每个通道各自 `areaResize` 到 **488×712（宽×高）**，**不保持长宽比、不补边**；尺寸正好相同就不缩；再 `v / 255`（Float 除，不减均值、不除方差）；排列 **CHW**：先整个 R 平面、再 G、再 B，每个平面行优先（`y·488 + x`）。 | F5: `uvModelInput` |
| `GridMap(grid, rect, quarters)` | 网格 `[Float]`（2·45·31） | `grid.count` 必须是 2790（Swift 是 `precondition`，Kotlin 也要在入口检查）；`quarters` 先取模到 0–3。存储 `grid[c·31·45 + y·31 + x]`，`c = 0` 是 x 平面、`c = 1` 是 y 平面。 | F5: `gridMap` |
| `GridMap.gridValue(u, v)` | 页面坐标 → 网格值 (x, y)，Double | `fx = u·30`，`fy = v·44`；`i = min(29, max(0, Int(floor(fx))))`，`j = min(43, max(0, Int(floor(fy))))`；`ax = fx − i`，`ay = fy − j`；**不钳 `ax`、`ay`**：`u`、`v` 出了 [0,1]，按边上一格**线性外推**（`ax` 可以 < 0 或 > 1）。每个平面：`top = g(i,j)(1−ax) + g(i+1,j)ax`，`bot = g(i,j+1)(1−ax) + g(i+1,j+1)ax`，`val = top(1−ay) + bot·ay`。全程 Double（网格值从 Float 转 Double）。`u = 1` 时 `i = 29`、`ax = 1`。 | F5: `gridMap` 里 (1,1)、(−0.05,0.5) |
| `GridMap.point(u, v)` | → 原图连续坐标 `Pt` | ① `(gx, gy) = gridValue(u, v)`；② `(uw, uh)` = 转正后裁块的宽高：`quarters` 偶数 `(rect.w, rect.h)`，奇数 `(rect.h, rect.w)`；③ **align_corners**：`x = 0.5 + (gx+1)/2·(uw−1)`，`y = 0.5 + (gy+1)/2·(uh−1)`（−1 是第一个像素的**中心** 0.5，+1 是最后一个像素的中心 `uw − 0.5`；`+0.5` 是像素中心约定，见约定 2）；④ 反转回裁块方位：`rotatePoint90(p, w: uw, h: uh, quarters: (4 − quarters) % 4)`（`w`、`h` 是**转正后**的尺寸，即反转前的尺寸；`quarters = 0` 时 `(4−0)%4 = 0`，不转）；⑤ 加 `rect.x0`、`rect.y0`。 | F5: `gridMap`（`quarters` 0–3 各 6 点）。**已用 Python 对过**：照这个公式算，24 个点全部在 1e-3 以内。 |
| `SubMap(base, u0, u1, v0, v1)` | | `point(u, v) = base.point(u0 + u·(u1−u0), v0 + v·(v1−v0))`。裁边、切跨页、增强裁边都用它。 | 间接：F5 `offFrameMask` |
| `RotatedMap(base, quarters)` | | 本地展平路径下，把照片方位的映射换成转正后页面的映射。`quarters` 1：`base.point(v, 1−u)`；2：`base.point(1−u, 1−v)`；3：`base.point(1−v, u)`；0：`base.point(u, v)`。 | 无 |
| `dilateMask(m, w, h, radius)` | `[UInt8]` → `[UInt8]` | 方形结构元，半径 `r ≤ 0` 原样返回；先横向（写到临时数组）再纵向；输出 0/1。 | F5: `dilateMask` |
| `uvMaskBlock(block, rect, quarters, mask, maskW, maskH, srcW, srcH, dilate, fill=40)` | 已转正的裁块 → 同尺寸 | **实验，默认关。** `dm = dilateMask(mask, …, dilate)`；每个裁块像素 `(x, y)`：中心 `(x+0.5, y+0.5)` 反转 `(4−q)%4` 回裁块方位，加 `rect` 得原图连续坐标，乘 `maskW/srcW`、`maskH/srcH`，`Int(floor)` 取掩膜格；出界或 `dm == 0` 就涂成 `fill`（40，三通道）。流水线里 `dilate = max(1, Int(0.015·max(aw, ah)))`。 | 无（要移植时自己写） |
| `growToFrame(m, mask, maskW, maskH, srcW, srcH, maxGrow=0.2, step=0.005)` | → 上右下左四个外推量（页面宽/高的比例） | **默认关。** 对每条边，`e` 从 0 起**累加** `step`（Double 累加，不是 `k·step`），到 `e + step ≤ maxGrow + 1e-9` 为止；每个 `e` 在边中间 80% 上取 21 个点 `a = 0.1 + 0.8k/20`（k 0–20），页面坐标：上 `(a, −e)`、右 `(1+e, a)`、下 `(a, 1+e)`、左 `(−e, a)`，过 `m.point`；出了原图（`x<0 或 y<0 或 ≥ 宽/高`）计 `out`，否则取掩膜格 `Int(p.x·sx)`（截断）、在掩膜里计 `inMask`。`2·out ≥ 21`：取这个 `e`，结束这条边；否则画面内点数 > 0 且 `inMask < 0.6·画面内点数`：这条边不长（0），结束。 | F5: `growToFrame` |
| `offFrameMask(m, outW, outH, srcW, srcH)` | → `[Bool]`（outW·outH） | 每个输出像素中心 `((x+0.5)/outW, (y+0.5)/outH)` 过映射，落在原图外（`<0` 或 `≥ 宽/高`）为真。 | F5: `offFrameMask` |

要点：`growToFrame` 的 `step`、21 点、0.6 都是源码常数；默认关的原因见 7.2。

### 7.4 `ScanTrim.swift`：逐函数

分析图：把页面（转正后）面积平均缩到长边 600（`fitLongSide(…, 600)`）。四边编号 0 上 1 右 2 下 3 左（转正后页面）。

| 函数 | 输入 → 输出 | 约定和容易错的地方 | 对拍 |
|---|---|---|---|
| `projectMask(map, outW, outH, mask, maskW, maskH, srcW, srcH, outside=false)` | 原图上的掩膜 → 页面网格上的 `[Bool]` | 每个输出像素取中心 `((x+0.5)/outW, (y+0.5)/outH)` 过映射；`mx = Int(floor(p.x·maskW/srcW))`（**floor**，负数得负）；出界给 `outside`（调用处都不传，即 false），否则 `mask[…] != 0`。最近邻。 | F5: `projectMask`（含 `rows` 字符串） |
| `sideIndex(side, a, d, w, h)` | | 第 `a` 条线上从第 `side` 边往里第 `d` 个像素的下标：0 `d·w + a`；1 `a·w + (w−1−d)`；2 `(h−1−d)·w + a`；3 `a·w + d`。 | 无 |
| `outerFrameProfile(ink, w, h, side, from, depthMax)` | → `[Int?]`（沿边每条线一个，nil 为没找到） | 左右边（`side` 奇数）找竖线，上下边找横线。长线：沿边方向的连续墨长 ≥ `max(8, Int(0.03·边长))`。每条线从 `max(0, from)` 到 `min(depthMax, 深度)−1` 找第一个“墨且所在连续墨长够长”的 `d`。`d` 是离边的**绝对**距离（不是从 `from` 起算）。Swift 的 `a..<b` 在 `a > b` 时会崩，Kotlin 用空区间。 | 间接：F5 `trimFlattened` |
| `shadowGain1D(L, W, axis, maxBand=0.18, maxGain=1.6, sigmaFraction=0.008)` | 亮度、纸白曲面 → `[Float]`（`axis` 0 每列，1 每行） | 见 7.5。 | F5: `shadowGain1D` |
| `trimFlattened(page, notPage, gutterSide, params)` | → `TrimResult` | 见下。 | F5: `trimFlattened`（输入页没存，见 7.8） |
| `fillFingers(page, skinFull, skinW, skinH, cropFraction, frameDepth)` | → `FingerResult` | 见下。 | F5: `fillFingers` |
| `fillMaskPaper(page, mask, maskW, maskH)` | 掩膜为真的像素填纸色 | 纸色 = 页面亮度每 7 个取一个（从 0 起）的第 85 百分位 `p85`；再每 5 个像素（从 0 起）里 `L ≥ p85` 的 RGB 各取 0.5 百分位（`percentile`，排序版）。没有这样的像素就什么也不做。像素 `(x, y)` 取掩膜格 `(min(maskW−1, x·maskW/W), min(maskH−1, y·maskH/H))`（整数除）。 | 无 |

`trimFlattened` 常数（`TrimParams`）：`analysisLong = 600`；`band = 0.15`（普通边最多裁 15%）；`gutterBand = 0.24`（书沟边 24%）；`notPageFrac = 0.4`；`valleyRise = 0.06`；`valleyDepth = 0.05`；`keepMargin = 0.01`；`noFrameLimit = 0.06`；`marginPaperFrac = 0.6`。`valleyRise`、`valleyDepth` 是 Float，和 `P`（Float）相乘。

流程（每条边 `side`，`depthN` = 该边方向的页面深度像素数，左右边是宽，上下边是高；`along` 是沿边长度）：
- 准备：`L = areaResize(page.luma())`；`P` = `L` 中间区域（`y` 从 `h/4` 到 `3h/4`、`x` 从 `w/4` 到 `3w/4`，步长 2）的第 90 百分位；`ink = L < 0.5·P && !np`（`np` 长度不是 `w·h` 就当全 false）。
- `isGutter = side == gutterSide || (gutterSide < 0 && side 是左右边)`。`bandPx = max(2, Int(band·depthN))`（`band` 按是否书沟边取 0.15 或 0.24）。`a0 = Int(0.05·along)`，`a1 = max(a0+1, Int(0.95·along))`：只看中间 90% 的线。
- 1 背景线：`frac(d)` = 第 `d` 层里 `np` 为真的占比（分母 `a1−a0`）。`bgInset` 从 0 起，当 `frac(bgInset) ≥ 0.4` **或** `frac(bgInset+1) ≥ 0.4`（后者要 `bgInset+1 < bandPx`）时加 1，到 `bandPx` 为止。（允许隔一层空。）
- 2 邻页谷（只在 `isGutter && bgInset + 3 < bandPx`）：每层 `d`（0..<bandPx）取 `L` 沿边中间 80%（`a` 从 `Int(0.1·along)` 到 `Int(0.9·along)`，步长 2）的第 85 百分位 `q[d]`；`r = max(2, Int(0.01·depthN))`；`qs[d]` = `q` 在 `[d−r, d+r]`（钳到 `[0, bandPx−1]`）的平均，分母用实际个数。`dmin` 从 `bgInset+2` 起，在 `d ∈ [bgInset+2, bandPx−r)` 里找 `qs` 最小者（严格 `<`，并列取小的）；`outside = max(qs[bgInset...dmin])`。成立条件：`dmin < bandPx − r − 1` 且 `outside − qs[dmin] ≥ 0.06·P` 且 `P − qs[dmin] ≥ 0.05·P`。**待核对**：`bandPx − r < bgInset + 2` 时 Swift 的 `..<` 会运行时崩，没有样例碰到；Kotlin 用空区间并保持“不成立”。
- 3 画格线护栏：`prof = outerFrameProfile(ink, side, from: bgInset, depthMax: Int(0.35·depthN))`；`a0..<a1` 里非 nil 的个数 ≥ `0.4·(a1−a0)` 才算找到：`frameD = Int(percentile(这些 d, 0.25))`，`frameDepth[side] = frameD/depthN`。`keep = Int(ceil(0.01·depthN))`。`inset = bgInset`；找到画格线且 `inset > frameD − keep`：`inset = max(0, frameD − keep)`，`guarded = true`。没找到画格线且 `inset > Int(0.06·depthN)`：`inset = Int(0.06·depthN)`，`guarded = true`。`inset > 0` 记 `reasons = "背景"`。
- 4 白边先验（找到画格线、`frameD − keep > inset`、且 `frameD ≤ 0.12·depthN`）：`thr = (isGutter ? 0.6 : 0.75)·P`；`isPaper(d)` = 第 `d` 层里 `L ≥ thr && !np` 的像素数 ≥ `0.6·(a1−a0)`；`start = frameD − keep`；若 `isPaper(start−1)`：`d` 从 `start` 往里（减小）走，`while d > inset && isPaper(d−1)`；`d > inset` 且 `start − d ≥ 0.01·depthN`（Double 比较）才 `inset = d`，`reasons = "白边外"`。
- 5 邻页谷生效（有 `valley` 且 `valley > inset`）：从 `valley` 往里再找最外画格线（`outerFrameProfile(from: valley, depthMax: Int(0.4·depthN))`，同样 40% 门槛、0.25 百分位）；找到 `innerD` 时要求 `innerD − valley ≥ 0.015·depthN`，没找到要求 `valley ≤ 0.06·depthN`；满足就 `inset = valley`，`reasons = "邻页谷"`，否则 `guarded = true`。
- `insets[side] = inset / depthN`（Double）。

`fillFingers` 要点：
- `skinFull` 是 `skinW×skinH`（分析图尺寸，**裁前**页面的），`labelComponents` 4 连通标记。
- `cropFraction = (cx, cy, cw, ch)`：裁后页面在裁前页面里的位置和大小（比例）；没裁就是 `(0,0,1,1)`。`frameDepth` 四个比例（上右下左，裁前页面），nil 按 0.04。
- 对每个肤色像素（中心 `((x+0.5)/skinW, (y+0.5)/skinH)`），落在裁后页面范围里的才算：离裁后页面某条边 `< 1%`（`tol = 0.01`，按**裁前**比例差）→ 该块“贴边”；在画格线以内（`fx > fd[3] && fx < 1−fd[1] && fy > fd[0] && fy < 1−fd[2]`）→ 该块的 `contentPx += 1`。
- 候选块：贴边且 `sizes[l] ≥ Int(0.0005·skinW·skinH)`（页面 0.05%）。`contentPx ≥ 0.001·skinW·skinH·cw·ch`（**压进画格线以内的像素 ≥ 页面 0.1% 才算压到画面**，第 5 轮 05、15、30 的误报是投影边缘几个像素造成的）：`coversContent = true`，`residualFraction += sizes[l] / (skinW·skinH·cw·ch)`（**用整块的大小**，包括裁后页面外的部分），不填。否则 `filled += 1`，整块标记待填。
- 填：待填掩膜 `dilateMask(radius: 1)`；纸色同 `fillMaskPaper`（每 7 个取 p85、每 5 个取 RGB 中位数），但这里没有“空就返回”的保护；页面像素 `(x, y)` 对应掩膜格 `mx = min(skinW−1, max(0, Int((cx + (x+0.5)/W·cw)·skinW)))`（截断，非 floor；值非负，两者相同），`my` 同理。
- 不为去手指裁内容。

### 7.5 `ScanPipeline.swift` 新函数、`ScanEnhance.swift`、`skinMask`

| 项 | 约定 |
|---|---|
| `localPageMap` | 就是旧 1.1 第 3、4 步和 1.1 末尾的柱面触发逻辑，抽成函数；`det == nil` 时整张图内收 2%（`QuadMap`）。 |
| `estimatePageAspect(src, options)` | 不识字、不跑模型：工作图 → `detectPage` → `localPageMap` → `outputSize(maxLong: maxOutputLong)`；返回 `min(w, h) / max(w, h)`（竖放，≤ 1）；找不到页面返回 nil。**不看方向**。 |
| `batchPageAspect(estimates)` | 只留 `0.5 < x < 0.95`（严格）的，升序；不到 3 个返回 nil；奇数个取中间，偶数个取中间两个的平均（Double）。 |
| `uvGridSane(g)` | 三个条件都要过：① 网格里没有非有限值、没有 `abs(v) > 1.3`；② 沿页面外框取 164 个点（`u = i/40` 从 (0,0) 到 (1,0)；(1, i/40)；(1−i/40, 1)；(0, 1−i/40)，`i` 0–40，每边都含两端，所以角点重复），过 `g.point`，用鞋带公式求面积（取绝对值 /2）；③ 面积 ≥ `0.25·rect.w·rect.h`（整数乘）。**注意**：源码注释写“值大体在 [-1.1, 1.1]”“四角按顺时针、没有翻折”，**代码只查 1.3 和面积，不查顺时针和翻折**；以代码为准。 |
| `FlattenModel` | `([Float]) async -> [Float]?`：输入 `uvModelInput` 的 3·712·488 个 Float，返回 2·45·31 个 Float 或 nil。见 7.6。 |
| `PageDetection.skinMask` | 分析图尺寸（`analysisSize`）的 `[UInt8]`，`fa.isSkin(x, y)` 为真记 1，其余 0；`fa` 是分析图的 `FeatureMaps`。背景本身是肤色（`skinBackground`）时，`detectPage` 已把 `fa.skinEnabled = false`，所以掩膜**全 0**。`isSkin` 的阈值见 3.4。`mainMask` 只有区域法（`method == "region"`）才有，直线法为空，此时 `np`、`skin` 都是 nil，`trimFlattened` 不用掩膜、`fillFingers` 不调用。 |

`enhancePage` 的两处改动（其余步骤同 3.7）：
1. **一维增益**（`EnhanceParams.shadowGain1D` 默认 true）：`colG = shadowGain1D(L, W, axis: 0)`（长度 `w`），`rowG = shadowGain1D(L, W, axis: 1)`（长度 `h`），两个都用同一张 `L` 和纸白曲面 `W`（不是先后叠加）。每个像素 `k = targetWhite / W[i] · colG[i % w] · rowG[i / w]`（Float，**从左到右**乘除），三通道同乘。
   `shadowGain1D` 每列（行）：`n` 是列数（`axis 0`）或行数，`m` 是另一维；`step = max(1, m/400)`；沿这条线每隔 `step` 取一点（从 0 起），`r = L / max(1, W)`；`total` 计所有取样点，`r ≥ 0.55` 的存进 `buf`；`buf.count ≥ total/4`（整数除）才估：`level = percentile(buf, 0.9)`，否则 nil。空的用左右最近的有值列线性插值（只有一边有就用那边的值；全空返回全 1）。再 `gaussianBlur` 一行 `n` 个数，`sigma = Float(max(1, 0.008·n))`；`ref = percentile(sm[n/4 ..< max(n/4+1, 3n/4)], 0.5)`。增益：`band = 0.18·n`；`edge = min(a, n−1−a)`；`edge ≥ band` 为 1；否则 `wgt = edge < 0.6·band ? 1 : (band − edge)/(0.4·band)`；`g = min(1.6, max(1, ref / max(0.05, sm[a])))`；`gain = 1 + (g−1)·wgt`。**只补暗、不压亮，最多 1.6 倍。**
2. **判灰度**：去黄之后，每隔 2 个像素（从 0 起）：`mx−mn > 28 && (mx−mn)/max(1,mx) > 0.15` 计 `colorful`；`mx−mn > 60 && (mx−mn)/max(1,mx) > 0.35` 计 `strong`。两个比例的分母都是 `max(1, n/2)`（整数除）。`isGray = colorFraction < 0.01 || (colorFraction < 0.15 && strongFraction < 0.002)`。原因（第 6 轮）：黑白漫画照片因为纸黄、暖光、残留手指，“有色”像素常有 1–9%，第 5 轮 31 张全部 > 1% 全存成彩色，偏黄偏灰。

### 7.6 模型接入点

- 输入：`uvModelInput` 的 `[Float]`，形状 `[1, 3, 712, 488]`（N、C、H、W），RGB 顺序，值 0–1。
- 输出：`grid2d`，形状 `[1, 2, 45, 31]`，取去掉 batch 的 `[2, 45, 31]`，摊平成 2790 个 Float：**先整个 x 平面、后整个 y 平面，每个平面 45 行（y）× 31 列（x），行优先**。值在 [−1, 1] 左右，**align_corners = True 约定**（−1 是第一个像素的中心，+1 是最后一个像素的中心）。这是 PyTorch 原模型 `UVDocnet` 第一个输出的原样；安卓推理端（ONNX 或 TFLite）要保证布局一致，**不要转置、不要换成 NHWC**。若转换后的模型输出是 `[1, 45, 31, 2]`（通道在最后），要自己重排成上面的顺序再交给 `GridMap`。
- 原模型：`models/uvdoc`（tanguymagne/UVDoc，MIT），`UVDocnet(num_filter=32, kernel_size=5)`，权重 `best_model.pkl` 的 `model_state`。第二个输出（3D 坐标）评测里没用。
- 评测的常驻进程协议（`modeltier/uvdoc_server.py` 和 `tool/UVDocClient.swift`）：标准输入输出，小端；请求 `int32 n` 加 `n` 个 `float32`（n = 0 退出）；回答 `int32 m`（= 2790）加 `m` 个 `float32`，再 1 个 `float32` 推理毫秒数。App 里不用这个协议，只要实现 `FlattenModel`。
- **未验证**：UVDoc 模型本身在安卓上的数值一致性（见 7.8）。输入归一化（只除以 255，不减均值）已和原仓库 demo.py 核对一致（12-10）。缩放不同：原仓库用 cv2.resize 默认的双线性，这里用面积平均（第 4–6 轮评测都按面积平均跑的）；两端都照 Swift 的面积平均做。

### 7.7 对拍样例 `functions-r5.json`

容差（文件头注释）：Float 张量和网格映射 ≤ 1e-3（相对）或 1e-3 像素；掩膜和整数结果逐位一致；图像统计 ≤ 0.5 灰度级。JSON 键如下，全部由 `tool/FixturesR5.swift` 生成，看生成代码就知道输入怎么构造。

| 键 | 测什么 | 输入怎么复现 | 比什么 |
|---|---|---|---|
| `uvCropRect`（3 例） | 外扩、floor/ceil、钳到图内 | 每例 JSON 里给了 `quad`（4 点）、`image`（宽高）、`margin` 0.05 | `rect = [x0, y0, w, h]` 四个整数逐位一致。第 2 例四角出界，第 3 例带小数。 |
| `uvModelInput` | CHW 顺序、`/255`、面积平均缩放 | `r5-page.png`（300×420 灰度页，三通道相同）；注意 300×420 比 488×712 **小**，所以这条走的是 `areaResize` 的**放大**路径（权重按 3.1 的通式算，每个输出格覆盖的源区间 `[j·s, (j+1)·s)`，`s = 源/目标 < 1`），不能换成双线性 | `count = 1042368`；3 个平面各自的 `channelSums`（相对 1e-3；**源码是 Float 累加后再转 Double**，不同累加顺序末位会差，所以别要求逐位）；`samples` 7 个下标的值（下标 `n−1`、`n` 是平面交界，测排列） |
| `gridMap`（4 个 `quarters`，每个 6 点） | 网格双线性、align_corners、外推、反转坐标 | 合成网格：`x(i,j) = −0.9 + 1.8·i/30 + 0.05·sin(π·j/44)`，`y(i,j) = −0.95 + 1.9·j/44 + 0.03·sin(π·i/30)`（i 列 0–30，j 行 0–44，Double 算完转 Float 存）；`rect = (40, 60, 500, 700)`；6 个 `(u, v)`：(0,0)、(1,0)、(0.5,0.5)、(0.25,0.8)、(1,1)、(−0.05,0.5) | 每个点的 `p`，≤ 1e-3 像素 |
| `warpGridMap` | 网格映射接 `warpPage`；网格外推（粗网格节点的 `u` 会超过 1） | 输入页 `r5-page.png` 先 `bilinearResize` 到 600×840（每个通道，`sample((x+0.5)·sx, (y+0.5)·sy)`，`sx = Float(300)/Float(600)`）；`warpPage(大图, GridMap(同上网格, rect, 0), 120×170, sourceScale: 1)` | 三通道 `means`、4 个 `pixels`（`xy` 是 [x, y]），≤ 0.5 灰度级。**这里要移植 `bilinearResize`。** |
| `shadowGain1D` | 书沟一维增益 | `L`：200×300 全 240；`x < 30` 的列 `L = 150 + 90·x/30`；`y = 40, 49, …, 257`（步长 9）的行，`x` 60–139 设成 30（墨）。`W` 全 240。`axis = 0` | 9 个列的增益（`x` = 0、5、10、20、29、35、50、100、199），≤ 1e-3 |
| `projectMask` | 掩膜投影、floor、像素中心 | 掩膜 48×64，`x` 10–29、`y` 20–39 为 1；`QuadMap(四角 (100,120)(860,100)(900,1180)(80,1200))`；输出 30×40；`srcW×srcH = 1000×1333` | `trueCount` 和 40 行字符串逐位一致 |
| `trimFlattened` | 背景线、护栏、`insets`、`reasons`、`guarded`、`frameDepth` | `proceduralPage(600×840)` 右边 `x` 576–599 涂 (60,50,45)；`notPage` = 分析图 429×600 里 `x ≥ 96%` 的格子；`gutterSide = 1` | `insets`（≤ 1e-3，期望只有右边 0.04196）、`reasons`、`guarded`、`frameDepth`。**输入页没存成文件，见 7.8。** |
| `fillFingers`（2 例） | 贴边、压进画格线判定、`residualFraction`、填纸色 | 例 1：400×560 页，肤色掩膜 `x` 0–17、`y` 200–259，`frameDepth = [nil, nil, nil, 0.06]`，`cropFraction = (0,0,1,1)`；例 2：掩膜另加 `x` 0–79、`y` 300–359 | `filled`、`coversContent`、`residualFraction`（例 2：0.0214 = 4800 / 224000）只依赖掩膜，可以直接对；例 1 的 `pixel_9_230` 要整页像素，**输入页没存**，见 7.8 |
| `growToFrame` | 外推步进、21 点、0.6 判据 | 网格同 `gridMap`；`rect = (0,0,600,800)`，`quarters = 0`；掩膜 60×80 全 1，`x ≥ 50` 设 0；`src = 600×800` | `ext`（上右下左）= [0.04, 0, 0.015, 0.08]，每个值必须落在同一个 0.005 档（我建议容差 1e-6，源码里没规定） |
| `offFrameMask` | 画面外判定 | `SubMap(GridMap 同上, u0 = −0.1, u1 = 1, v0 = 0, v1 = 1)`；输出 20×10；`src = 600×800` | 10 行字符串逐位一致 |
| `dilateMask` | 方形膨胀 | 10×8，1 在 (4,3) 和 (9,6)，半径 1 | 8 行字符串逐位一致 |
| `batchPageAspect`（2 例） | 过滤、中位数、少于 3 个返回 nil | `[0.66, 0.70, 0.67, 0.30, 1.4, 0.68]`；`[0.66, 0.70]` | 0.675；nil（JSON 里写成 −1） |

### 7.8 没覆盖到的地方（别以为对上了就全对）

1. **UVDoc 模型本身的数值一致性：没验证。** 要等 ONNX 或 TFLite 转好后，对着 PyTorch 在同一输入上的输出比（同样的 `uvModelInput` 向量，比 2790 个值）。样例里没有模型输入输出的真值向量，**待做**。
2. **带模型的整链场景样例：没有。** `fx01…fx04` 都是不带模型的本地路径（且可能已过期，见本章开头）；没有“块 → 模型 → 网格映射 → 重采样 → 填色 → 增强”整条链的输入输出。评测只在 31 张用户照片和 24 张合成样本上跑过（`round --model`、`synth-eval --model`，指标见 `rounds/`），照片不进仓库。
3. **输入页没存成文件的样例**：`trimFlattened`（600×840）和 `fillFingers` 例 1 的纸色像素用的是 `proceduralPage`，这个页是 CoreGraphics 画出来的（含文字），`fixtures-r5` 只把 300×420 的那张存成了 `r5-page.png`。Kotlin 端没法逐像素还原它。目前只能：`fillFingers` 对掩膜相关的三项；`trimFlattened` 自己画一页近似（浅灰底 `0.97`，页边留 7%，4 个黑框线宽 3，其中一格是 6 像素周期的网点，一格下半是灰块）看趋势。要完整对拍，需要 Mac 端把这两张页也存成 PNG，**待补**。
4. 没有样例的新函数：`uvGridSane`、`uvMaskBlock`、`RotatedMap`、`SubMap`（只间接）、`outerFrameProfile`（只间接）、`fillMaskPaper`、`estimatePageAspect`、`localPageMap`、`PageDetection.skinMask`；`enhancePage` 里的一维增益乘进纸白归一、新的判灰度规则，也没有单独的整图样例。旧 `fx01…fx04` 是否已过期，见本章开头。
5. `trimFlattened` 的邻页谷分支（书沟边、`valley` 成立）和白边先验分支，样例里只有一个简单例子（右边背景线 + 护栏），**没有覆盖邻页谷成立、白边先验成立的情形**。
6. `growCutOff`、`maskCropBackground`、`trimInsets = true` 三条默认关的路，只有 `growToFrame`、`offFrameMask`、`dilateMask` 有单函数样例，**整条路径没有样例**。
7. `uvModelInput` 样例走的是放大；真实照片的裁块（几千像素）走缩小，那条路由 3.1 的 `areaResize` 样例覆盖（`7×5→3×2`），本章没有新增。
8. 本章同样**没有编译、没有运行 Swift 程序**；只读了源码和 `fixtures/` 里的现有文件，另用 Python 验证了 `gridMap` 的 24 个点。


---

## 8. 第 7–9 轮：边带填白、扩散补平、没拍全提示、缺墨与新指标

对象：`ScanFill.swift`（新，第 7 轮）、`ScanTrim.swift` 的 `fillFingers`（第 7 轮改）、`ScanPipeline.swift` 的 trim 段（第 7–9 轮改）、`ScanQuality.swift` 的 `pageCutOff`，以及评测用的 `tool/VisualMetrics.swift` 新指标。现在共 14 个 Swift 文件（加了 `ScanFill.swift`）。
对拍样例：`functions-r7.json` 和 `r7-*.png`，由 `tool/FixturesR7.swift` 生成（`bin/scan fixtures-r7`，见 8.9）。
写法同第 7 章：只写代码里有的；行号不列，函数名为准；注释和代码对不上时以代码为准，列在 8.10。
**和前面章节的关系**：本章覆盖 7.1 第 7 步（展平后二次裁边和白边填色）、7.4 里 `fillFingers` 的描述（旧版：整块填、没有补平、最近邻放大）和 `ScanOptions` 的新字段；冲突时以本章和源码为准。**12-10 11 点已用第 9 轮代码重新生成 `functions.json`、`functions-r5.json`、`fx01…fx04`**，变化见 8.9。

### 8.1 `ScanOptions` 新字段：默认值

| 字段 | 默认 | 含义 |
|---|---|---|
| `junkFill` | `true` | 边带填白（`junkStripEvidence` + `applyJunkFill`）。评测命令行 `--no-junk` 关。 |
| `junk` | `JunkFillParams()` | 见 8.4.1 的常数表。 |
| `fingerInpaintMax` | `0.01` | 压到画面的贴边肤色块，面积 ≤ 页面 1% 的扩散补平；更大的保留、出提示。**只给手指那次 `fillFingers` 用**；“主块以外残块”那次不传（函数默认 0 = 关）。 |
| `gutterClip` | `false` | 书沟折线几何夹（`gutterClipMask`）。**关**，原因见 8.8。 |
| `gutterClipTol` | `0.004` | 几何夹容差，原图长边的比例（11:16 前按工作图，见 8.2 第 5.5 步）。样例 `gutterClipMask` 的 `tol` 是直接给的像素，和这个无关。 |
| `noFrameFill` | `0.0` | 某条边没有检出画格线（出血）时，残块和手指按多深当“白边”：**0 = 出血边不填**。传给 `fillFingers` 的 `noFrameDepth`。函数自己的默认值是 0.04，流水线覆盖成 0。第 6 轮是 4%，第 7 轮校准 18、26 的出血边被填掉 4–6% 的画（缺墨 +3–4%），改 0。 |
| `fillFrameMax` | `0.08` | 画格线深度喂给填色前封顶 8%：18、26、13 的“外框”被误检在 11–16% 深（画里的横线），不封顶会填进画里。 |
| `skinBorderOnly` | `true` | 手指只认有一部分伸到检出页面四边形以外的肤色块（`componentsOutside`）；关了就用整张肤色掩膜。 |
| `npMaxInk` | `0.03` | “主块以外”残块：画格线以外那部分有墨的比例超过它就不填（`fillFingers` 的 `maxInkFrac`）。 |

不变的：`postTrim = true`、`trimInsets = false`、`gutterTrim = false`、`gutterTrimMax = 0.04`、`growCutOff = false`、`trim = TrimParams()`（常数见 7.4）。`functions-r7.json` 的 `scanOptionsDefaults` 里有这些默认值的完整快照（含 `junk` 和 `trim`），移植完先对一遍。

### 8.2 trim 段的填色顺序（`scanPhoto`，`postTrim` 开）

1. `(tw, th) = fitLongSide(page, 600)`。`np`（“不是本页”）：`mainMask` 非空才有，`projectMask(upright, tw, th, 取反的主块, …)`。`skin`：`skinMask` 非空才有。`skinBorderOnly` 开时，先 `sm = componentsOutside(skinMask, aw, ah, polygon: 检出四边形)`，多边形的点是 `quad` 的角点乘 `aw/工作图宽`、`ah/工作图高`（缩到掩膜坐标）；再 `skin = projectMask(sm)`；`skin` 为真的格子从 `np` 里去掉。
2. `gs`（转正后书沟边）、`trimFlattened`、按 `trimInsets/gutterTrim` 决定裁不裁（默认都不裁，`ins` 全 0）：同 7.1。裁后 `crop0 = (x0/W, y0/H, (x1−x0)/W, (y1−y0)/H)`，没裁 `(0,0,1,1)`。
3. `log = [Bool](tw·th)`，全假（`fillLog`，记填过的格子，评测算缺墨用）。（12-10 11:16 起：`options.userQuad` 非 nil 时，页面映射落在用户四边形以外的格子先记真；这是另一个会话新加的“手动拖角”路径，默认 nil，本章不展开，源码是 `ScanManual.swift` 和 `scanPhoto` 里 `userQuad` 一段。）
4. `fillFrame[k] = min(trimFlattened.frameDepth[k], fillFrameMax)`（nil 保持 nil）。
5. **边带填白**（`junkFill`）：
   1. 算 `cutPage`（8.3）。
   2. `jr = junkStripEvidence(page, frameDepth: fillFrame, frameAsJunkAllowed: cutPage 取反, params: junk)`。
   3. 任一边有线：`filled = applyJunkFill(&page, lines: jr.lines, paper: paperColor(page))`；`log` 每格 `(x, y)` 取页面像素 `(min(W−1, (x·W + W/2)/tw), min(H−1, (y·H + H/2)/th))`（整数运算，先乘后加半再除），`filled` 为真则记真。注意 `W`、`H` 是此时（裁后）页面尺寸。
   4. `junkLines = jr.lines`。
   5. **（默认关）** `gutterClip && gs ≥ 0 && jr.lines[gs] == nil && det != nil && det.gutterSide ≥ 0`：`tol = gutterClipTol·max(原图宽, 原图高)`（**原图像素**，12-10 11:16 前是工作图）；`cm = gutterClipMask(map: upright, quad: det.quad.scaled(s), quadGutter: det.gutterSide, pageSide: gs, outW: tw, outH: th, tol, frameDepth: trimFlattened.frameDepth[gs])`（`s` = 原图宽/工作图宽；`det.quad` 是工作图坐标、`upright` 是原图坐标，11:16 前没换算，源码注释说第 7 轮在 02 上填掉 5% 就是这个比例错了）；有真值就 `fillMaskSoft(&page, cm, tw, th, paper: paperColor(page))`、`log` 并上 `cm`、`gutterClipped = true`。
6. **“主块以外”残块**：`np != nil` 时 `fillFingers(&page, skinFull: np, skinW: tw, skinH: th, cropFraction: crop0, frameDepth: fillFrame, noFrameDepth: noFrameFill, maxInkFrac: npMaxInk, fillLog: &log)`。`inpaintMax` 不传（0，不补平）；返回值丢弃。
7. **手指**：`skin != nil` 时 `fillFingers(&page, skinFull: skin, …, frameDepth: fillFrame, inpaintMax: fingerInpaintMax, noFrameDepth: noFrameFill, fillLog: &log)`（不传 `maxInkFrac`）。`coversContent` → 质量提示 `fingerOverContent`；`fingerArea = residualFraction`；`fingerContentArea = contentArea`；`fingerInpainted = inpainted`。
8. `fillLog = (log, tw, th, upright)`（`postTrim` 关时给全假的 log）。
9. 之后才是：被画面裁掉（`growCutOff`）的画面外填纸色、`pageCutOff` 提示（8.3）、跨页切分、增强。

三次改页面是串行的，后一次用的纸色（`paperColor` / `fillFingers` 内部的 p85 中位数）已经含前一次填的颜色。填色顺序不能换：先边带、再残块、再手指。

### 8.3 `cutPage` 和 `pageCutOff`（被画面裁掉的边）

`det` 是 `detectPage` 的结果（工作图坐标）；`det.quad.corners` 顺序 tl, tr, br, bl，所以第 `k` 条边是 `corners[k] → corners[(k+1)%4]`，`k` = 0 上、1 右、2 下、3 左（照片方位）；`sides = [det.top, det.right, det.bottom, det.left]`，每个有 `border: Bool`（检测说这条边在画面边框上）。

对每条边 `k`：`tol = 0.01·max(工作图宽, 工作图高)`（**1%**；`growCutOff` 那处用 2%，两处不一样）；`a`、`b` 是这条边两个端点；
`onFrame = (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > Wd − tol && b.x > Wd − tol) || (a.y > Hd − tol && b.y > Hd − tol)`（两个端点都靠同一条画面边）；
`被裁 = sides[k].border || onFrame`。

- 边带填白用的 `cutPage[(k + quarters) % 4] = 被裁`（照片方位的边号换到转正后：顺时针转 `quarters` 次，边号加 `quarters`）。`frameAsJunkAllowed = 取反`。第 9 轮加的：被画面裁掉的边上，不许“外框当垃圾条”（18 右边 2.5% 深的真外框被填掉，缺墨 +2.05%）。因为 `frameAsJunkClusters` 现在是 1_000_000，这条护栏实际不起作用，但参数还在，别丢。
- 质量提示：任何一条边 `被裁` → `quality.pageCutOff = true`。这一段在 `if let d = det` 里、不受 `postTrim` 和 `junkFill` 影响，放在 trim 段**之后**、跨页切分之前。`det == nil` 不提示。
- `pageCutOff` 的提示文字和排序见 8.6。

### 8.4 `ScanFill.swift`：逐函数

#### 8.4.1 `JunkFillParams` 常数

| 字段 | 默认 | |
|---|---|---|
| `analysisLong` | 600 | 页面面积平均缩到长边 600；已经 ≤ 600 就不缩（**不放大**，样例页 300×420 就是原尺寸） |
| `whiteFrom`, `whiteTo` | 0.10, 0.25 | 白行判定段（离边的深度比例） |
| `whiteFrac` | 0.9 | 判定段里纸像素占比 ≥ 这个才是白行 |
| `paperRel` | 0.8（Float） | 纸 = 亮度 ≥ `paperRel·P` |
| `junkRel` | 0.7（Float） | 垃圾 = 簇剖面 < `junkRel·该簇纸白` |
| `band` | 0.12 | 只看最外 12% |
| `wobble` | 2 | 每簇容许的摆动（分析图像素） |
| `frameAsJunkClusters` | **1_000_000（关）** | 见 8.8 |
| `normalize` | `true` | 取证前按当地纸白归一 |
| `frameAsJunkMaxDepth` | 0.04 | 只有 4% 以内的“外框”才可能是页厚线 |
| `edgeWalk` | **0.0** | 每簇内沿从 J 往里最多走多少（页面深度比例）；0 = 只填到 J+1 附近，不往里走 |

#### 8.4.2 `junkStripEvidence(page, frameDepth, frameAsJunkAllowed, params) → JunkFillResult`

做什么：找输出页四周边带里“贯通整条边”的垃圾条（页厚竖条、书沟暗带、邻页卷边），返回每条边的填白线。原理：垃圾条沿边从头贯通到尾，连上下白边、画格之间的白缝都穿过去；内容（出血画格）到了白缝和白边就断。

返回：`lines[4]`（上右下左，`(a, b)?`：沿边位置 `t ∈ [0,1]` → 深度比例 `a + b·t`，nil = 没动）、`clusters[4]`（白行簇个数）、`evidence[4]`（≥ 2 簇且分在两半）、`frameWasJunk[4]`。

步骤（全程 Float 算像素、Double 算几何）：
1. `(w, h) = fitLongSide(page.w, page.h, 600)`；`L = areaResize(page.luma(), w, h)`。
2. `normalize`：`r = max(3, Int(0.06·max(w, h)))`；`m1[y][x]` = `L` 在 `[x−r, x+r]`（钳边）的最大值（初值 0）；`m2[y][x]` = `m1` 在 `[y−r, y+r]` 的最大值；`bg = gaussianBlur(m2, sigma: Float(r)/2)`；`gmax = bg 里的最大值`；`L[i] = L[i] / max(1e-3, bg[i]) · gmax`。作用：去掉阴影，下半页整体变暗时白缝也认得出（样例 `shadow-*`）。
3. `P = percentile(中央区, 0.9)`，中央区 = 归一后的 `L` 在 `y` 从 `h/4` 到 `3h/4`（不含）、`x` 从 `w/4` 到 `3w/4`（不含）、步长 2。
4. 每条边 `side`（0 上 1 右 2 下 3 左；`vertical = side` 为奇数）：`along` = 沿边长度（左右边是 `h`）；`depthN` = 深度方向长度（左右边是 `w`）；`d0 = Int(0.10·depthN)`，`d1 = max(d0+1, Int(0.25·depthN))`；`bandN = max(3, Int(0.12·depthN))`。
5. **白行**：线 `a`（沿边第 `a` 行/列）上 `d ∈ [d0, d1)` 的像素（`sideIndex(side, a, d)`）里 `L ≥ 0.8·P` 的个数 ≥ `0.9·(d1−d0)`（Double 比较）→ `white[a]`。
6. **成簇**：从 `a = 0` 起扫：白就加进当前簇、间隙清零；不白且当前簇非空时间隙 +1，间隙 > 2 就收尾（簇里白行数 ≥ 2 才算），清空；扫完剩下的簇同样 ≥ 2 才收。**簇里只存白行下标**，间隙里的不白行不存（两行白之间隔 ≤ 2 行不白仍是同一簇）。`clusters[side] = 簇数`，< 2 → 这条边结束（`evidence` 为假）。
7. 簇中心 `center = Σ下标 / 个数 / along`；要有 `< 0.5` 的和 `≥ 0.5` 的各至少一个，否则结束（`evidence` 为假）。**`evidence[side] = true` 在这之后、剖面算完才赋**，所以走到这里的边 `evidence` 为真，哪怕后面没出线。
8. 每簇：`prof[d]`（`d ∈ [0, bandN)`）= 簇内所有行在深度 `d` 的 `L` 的中位数（`percentile(…, 0.5)`，下标 `round((n−1)/2)` 取整，见 4.3）；`level` = 簇内所有行、`d` 从 `d0` 到 `d1`（不含）步长 2 的 `L` 的中位数（簇自己的纸白）。
9. 搜索上限 `limit = frameDepth[side] 非 nil ? min(bandN, Int((frameDepth − 0.003)·depthN)) : bandN`（`Int` 截断；负数得 ≤ 0，等于不搜）。画格线护栏：只在外框线以外找。
10. **外框当垃圾条**（默认关）：`limit < bandN && frameAsJunkAllowed[side] && 簇数 ≥ frameAsJunkClusters && frameDepth 非 nil && frameDepth ≤ frameAsJunkMaxDepth` 时，`fd = min(bandN−1, Int(frameDepth·depthN))`；若**每个簇**在 `e ∈ [max(0, fd−wobble), min(bandN−1, fd+wobble)]` 里都有 `prof[e] < 0.7·level`，则 `limit = bandN`，`frameWasJunk[side] = true`。
11. **J**：`d` 从 0 到 `limit−1`：若每个簇在 `e ∈ [max(0, d−wobble), min(bandN−1, d+wobble)]` 里**有** `prof[e] < junkRel·level`，则 `J = d`（取**最大**的这样的 `d`，不是第一个）。没有 `J`（< 0）→ 这条边不出线。
12. **每簇内沿**：`e = J`；`q` 从 `J` 到 `min(bandN−1, J+wobble)`，`prof[q] < 0.7·level` 就 `e = q`（取最靠里的暗处）；`cap = min(bandN, max(limit, J+1), J+1 + Int(edgeWalk·depthN))`；（源码里还有 `if e > J + wobble { e = J }`，由上一步的范围保证永远不成立）；`while e+1 < cap && prof[e+1] < paperRel·level { e += 1 }`（`edgeWalk = 0` 时 `cap = J+1`，循环一次也不走）；内沿 `edge = (e+1)/depthN`，对应簇中心。
13. **拟线**：内沿个数 ≥ 5：最小二乘 `edge = my + b·(center − mx)`，`b = sxy/sxx`（`sxx ≤ 1e-9` 时 `b = 0`），`a = my − b·mx`；< 5：`a = 排序后 edges[count/2]`（偶数个取偏大那个，不是平均）、`b = 0`。
14. 封顶：`a = min(a, band)`，`b = max(−band, min(band, b))`（`band = 0.12`）。`a` 下限不夹。

边界情形：`lines` 里的 `a`、`b` 是 Double，用页面比例，不是像素；一个边上簇数 ≥ 2 但都在同一半 → `clusters` 有数、`evidence` 假；缺一个白缝（暗条在某白缝里断开）→ 没有 `J`、不出线。

样例：`functions-r7.json › junkStripEvidence`（10 个 case，输入 `r7-junk-*.png`）。

#### 8.4.3 `applyJunkFill(&page, lines, paper) → [Bool]`

按填白线把边带填成纸色，返回页面**全分辨率**的“已填”掩膜（`W·H`）。逐像素 `(x, y)`：对 4 条边中有线的，`t = 竖边取 (y+0.5)/H，横边取 (x+0.5)/W`；`depthPx = 竖边 W，横边 H`；`lim = max(0, a + b·t)·depthPx`；`d` = 离该边的距离：上 `y+0.5`、右 `W−x−0.5`、下 `H−y−0.5`、左 `x+0.5`；`α_边 = clamp((lim + 1.5 − d)/1.5, 0, 1)`（`d ≤ lim` 全填，之后 1.5 像素线性过渡）；`α = max(各边)`。`α > 0` 就 `px = px·(1−α) + paper·α`（三通道，Float）；`α ≥ 0.5` 记入掩膜。

样例：`applyJunkFill`（暗条页：`rowR_y10_x0to19` 和 `rowR_y400_x0to19` 两行 R 值能看到软边和**没盖住的残条**——y=400 那里暗条宽 15 像素，填白线只到约 12.3 像素，x 12–14 仍是 150；这是参考实现的行为，见 8.4.2 第 12 步 `edgeWalk = 0`；合成四边页：`probes` 里 (25,2) 是 α=0.667 的软边）。

#### 8.4.4 `paperColor(page) → (r, g, b)`

`L = page.luma()`；`p85 = percentile(每 7 个取一个（从 0 起）, 0.85)`；再每 5 个像素（从 0 起）里 `L ≥ p85` 的 R、G、B 各取中位数（`percentile(…, 0.5)`）。没有这样的像素返回 `(245, 245, 245)`（实际走不到：至少有最大值那个像素，除非页是空的）。**注意**：这里有空数组保护，`fillFingers` 内部那份同样的算法没有（结果是 0）；和 `fillMaskPaper` 一样的取法。
样例：`paperColor`（3 例）。

#### 8.4.5 `inpaintPushPull(&page, mask)`

多尺度推拉扩散补平：`mask` 为真的像素按周围已知像素补，只改掩膜内的像素（样例 `changedOutsideMask` 全 0）。
1. 掩膜外接框 `[x0,x1]×[y0,y1]`（含端点），向外各扩 8 像素并钳到页面；掩膜全空直接返回。框宽 `bw`、高 `bh`。
2. 三个通道各做一遍：第 0 级 `v` = 已知像素的值（掩膜外）、未知为 0；权重 `wt` = 已知 1、未知 0。
3. **拉**：每级 2×2 合并成下一级，新尺寸 `nw = max(1, (w+1)/2)`、`nh` 同理；每个新格取它覆盖的 2×2 里在范围内的格（`xx = 2x + dx`），`sv = Σ v·wt`、`sw = Σ wt`；`nv = sw > 0 ? sv/sw : 0`，`nwt = min(1, sw)`；到 `w ≤ 1 && h ≤ 1` 为止。
4. **推**：从倒数第二级往回到第 0 级：每个 `wt < 1` 的格，取上一级（更粗）的双线性：`fx = min(c.w−1, max(0, (x+0.5)/2 − 0.5))`、`fy` 同理；`ix = Int(fx)`、`ax = fx − ix`；`ix1 = min(c.w−1, ix+1)`；标准双线性；`v = wt·v + (1−wt)·up`，`wt = 1`。`wt ≥ 1` 的格不动。
5. 第 0 级里掩膜内的像素写回页面。
边界情形：整幅都是洞 → 没有已知像素，所有级权重 0，结果三通道全 0（样例 `all-masked`）；洞贴边只靠一侧补（`hole-in-corner` 误差最大，30 左右，因为是外推）。
样例：`inpaintPushPull`（6 例，输入 `r7-gradient.png`），比 `holeMean`、`holeMaxAbsErrVsOriginal`、`probes`，容差 1e-3 相对（Float）。

#### 8.4.6 `fillMaskSoft(&page, mask, maskW, maskH, paper)`

掩膜（任意尺寸，覆盖整页）软边填纸色：`soft = gaussianBlur(掩膜 0/1 的 Float 平面, sigma: 1)`；每个页面像素中心 `fx = Float((x+0.5)/W·maskW)`、`fy = Float((y+0.5)/H·maskH)`（先 Double 再转 Float），`a = min(1, 2·soft.sample(fx, fy))`；`a > 0.01` 才混：`px = px·(1−a) + paper·a`。因子 2：掩膜边界（模糊值 0.5）处 `a = 1`。`fillFingers` 末尾的软边填色是同样的做法（掩膜是膨胀后的、坐标换了裁后的 `cropFraction`）。
样例：`fillMaskSoft`。

#### 8.4.7 `gutterClipMask(map, quad, quadGutter, pageSide, outW, outH, tol, band = 0.12, frameDepth) → [Bool]`（默认关）

输出页（分析图 `outW×outH`）上，来源点落在本地检出四边形的书沟边外侧、超出 `tol`（工作图像素）的格子。
1. `a = corners[g]`、`b = corners[(g+1)%4]`，`c` = 四角平均；`n0 = (−(b.y−a.y), b.x−a.x)`，单位化成 `n`；若 `(c − a)·n > 0` 则 `n = −n`（法向朝外）。
2. `lim = min(band, frameDepth.map { $0 − 0.003 } ?? band)`。
3. 每格 `(x, y)`：`u = (x+0.5)/outW`、`v = (y+0.5)/outH`；`depth` = 页面边 `pageSide` 的深度：0 上 `v`、1 右 `1−u`、2 下 `1−v`、3 左 `u`；`depth ≥ lim` 跳过；`p = map.point(u, v)`；`(p − a)·n > tol` 则为真。
边界情形：`g` 是四边形的边号（照片方位），`pageSide` 是它在转正页面上的边号，两者不一定相等（旋转过）；`map` 是页面映射（不是四边形本身，二者相同则全空，样例 `inside-nothing`）。
样例：`gutterClipMask`（6 例，每例 30×40 的 0/1 字符串，逐位一致）。

#### 8.4.8 `borderConnected(mask, w, h) → [UInt8]`

掩膜（0 / 非 0）里和图像边框 4 邻接连通的部分（输出 0/1）。初始栈：上、下两行所有格和左、右两列所有格；用栈（后进先出）做洪水填充，只经掩膜为真且没访问过的格。对角相接不算。样例：`borderConnected`（字符串图）。

#### 8.4.9 `componentsOutside(mask, w, h, polygon) → [UInt8]`

掩膜里有像素落在多边形外（或在图像最外一圈格子上）的 4 邻接连通块（整块保留，输出 0/1）。每个块里任一像素：`x == 0 || y == 0 || x == w−1 || y == h−1 || !pointInPolygon(Pt(x+0.5, y+0.5), polygon)` 就整块保留。块按行优先发现。样例：`componentsOutside`。

#### 8.4.10 `pointInPolygon(p, poly) → Bool`

射线法：`inside` 初值 false，`j = n−1`；`i` 从 0 起，`a = poly[i]`、`b = poly[j]`；`(a.y > p.y) != (b.y > p.y)` 且 `p.x < (b.x − a.x)·(p.y − a.y)/(b.y − a.y) + a.x` 就翻转；`j = i`。全 Double。边上、顶点上的点结果由严格不等号定（样例 `pointInPolygon` 里 `(10,2)` 假、`(0,5)` 真、`(7,4)` 假、`(3,4)` 真），**别改成 ≤**。

### 8.5 `fillFingers`（第 7 轮版）

签名：`fillFingers(&page, skinFull, skinW, skinH, cropFraction: (cx, cy, cw, ch), frameDepth: [Double?], inpaintMax = 0, noFrameDepth = 0.04, maxInkFrac: Double? = nil, fillLog: inout [Bool]) → FingerResult`。`FingerResult`：`filled`（填纸色的块数）、`coversContent`、`residualFraction`、`inpainted`（补平的块数）、`skippedInk`（因墨护栏没填的块数）、`contentArea`（压到画面的块总面积 / 页面，补平的、保留的都算）。

`skinFull` 是 `skinW×skinH`（分析图尺寸，**裁前**页面）的 `[Bool]`；`page` 是裁后页面；`cropFraction` 是裁后页面在裁前页面里的位置和大小（比例）；`frameDepth` 是裁前页面四边画格线离边的比例（上右下左），nil 按 `noFrameDepth`（`fd[k] = frameDepth[k] ?? noFrameDepth`）。

步骤：
0. **墨图**（仅 `maxInkFrac != nil`）：`L = areaResize(page.luma(), skinW, skinH)`；`m1` = `L` 在 `[x−5, x+5]` 的最大值，`m2` = `m1` 在 `[y−5, y+5]` 的最大值（钳边）；`P = percentile(L 每 3 个取一个, 0.9)`；`ink[i] = L[i] < 0.6·m2[i] && m2[i] > 0.5·P`。
1. `labelComponents(skinFull)`（4 邻接）；没有块就返回（全 0 的 `res`）。
2. 对每个肤色像素（中心 `((x+0.5)/skinW, (y+0.5)/skinH)`），先看是否落在裁后页面范围里（`cx0 = cx`、`cx1 = cx + cw`、`cy0 = cy`、`cy1 = cy + ch`，范围外跳过）；离裁后页面某边 `< 0.01`（`fx − cx0`、`cx1 − fx`、`fy − cy0`、`cy1 − fy`，按**裁前**比例）→ 该块 `touches`；在画格线以内（`fx > fd[3] && fx < 1 − fd[1] && fy > fd[0] && fy < 1 − fd[2]`）→ 该块 `contentPx += 1`。
3. 候选块：`touches && size ≥ Int(0.0005·skinW·skinH)`（页面 0.05%）。对每个候选块（块号升序）：
   - `content = contentPx ≥ 0.001·skinW·skinH·cw·ch`（Double）；`areaFrac = size / (skinW·skinH·cw·ch)`（**用整块**，含裁掉的部分）。
   - `content` 为真：`contentArea += areaFrac`；若 `areaFrac ≤ inpaintMax`：记入补平列表、`inpainted += 1`，下一块；否则 `coversContent = true`、`residualFraction += areaFrac`，下一块（不填）。
   - `content` 为假：若 `maxInkFrac != nil`：数块里**不在画格线以内**的像素（不限裁后范围）`n` 和其中墨图为真的 `ink`；`n > 0 && ink > maxInkFrac·n` → `skippedInk += 1`，下一块。否则 `filled += 1`，整块记入待填。
4. **补平**（有补平列表）：`im` = 补平块的掩膜；`dm = dilateMask(im, radius 1)`；`fillLog[i] = true` 对所有 `dm[i] ≠ 0`；页面全分辨率掩膜 `full[x,y] = dm[my·skinW + mx] ≠ 0`，`mx = min(skinW−1, max(0, Int((cx + (x+0.5)/W·cw)·skinW)))`、`my` 同理（`Int` 截断）；`inpaintPushPull(&page, full)`。
5. **填色**（`filled > 0` 才做，否则此处返回）：`fm = dilateMask(待填, radius 1)`；**把画格线以内的格子清零**（`fx > fd[3] && fx < 1−fd[1] && fy > fd[0] && fy < 1−fd[2]` 的格不填：块里伸进画格的部分不动，第 7 轮校准：整块填让 02 缺墨 0.09% → 4.8%）；`fillLog[i] = true` 对剩下的；纸色 = 此时（补平之后）页面的 p85 中位数（同 `paperColor`，但没有“空返回”保护）；软边：`soft = gaussianBlur(fm 的 Float 平面, sigma: 1)`；页面像素 `fx = Float((cx + (x+0.5)/W·cw)·skinW)`、`fy` 同理，`a = min(1, 2·soft.sample(fx, fy))`，`a > 0.01` 才混。
边界情形：`areaFrac == inpaintMax` 算补平（`≤`）；`inpaintMax = 0` 时一切压画块都是 `coversContent`；`frameDepth` 全 nil 且 `noFrameDepth = 0` → `fd` 全 0，整块都算“在画格线以内”，所以出血边的块不是被填而是被补平或保留；块在画格线以外但有墨（出血的画）被护栏拦下（`skippedInk`）。`maxInkFrac` 的墨图用 `page` 缩到 `skinW×skinH` 算，**裁过的页面会和肤色掩膜错位**（8.10 第 6 条，流水线默认不裁，所以没影响）。
（12-10 11 点后 `FingerResult` 多了 `contentMask: [Bool]`，压画块的掩膜，只给评测导出用，不影响结果，移植可不做。）
样例：`fillFingers`（12 例；输入 `r7-finger-page.png`、`r7-finger-page-crop.png`）。比 `filled`、`coversContent`、`residualFraction`、`inpainted`、`skippedInk`、`contentArea`（面积比 ≤ 1e-9）、`fillLog.count/bbox/hash`（逐位一致）、`means`（≤ 0.05）、`probes`（≤ 0.5 灰度）。

### 8.6 `ScanQuality.swift`：没拍全提示

`QualityReport.pageCutOff: Bool`；`hints` 的顺序固定：没拍全 → 手指挡住 → 背景和纸颜色太接近 → 没认出字 → 糊 → 太暗 → 反光。文字（逐字）：

| 条件 | 提示 |
|---|---|
| `pageCutOff` | 这一页没拍全，建议重拍 |
| `fingerOverContent` | 手指挡住了部分画面，建议重拍 |
| `lowContrastBackground` | 背景和纸颜色太接近，四角可能不准；放在深色桌面上重拍，或手动拖角 |
| `orientationUnsure` | 这页没认出字，方向是按同批其它页定的，请确认 |
| `blurry` | 照片有点糊，建议重拍 |
| `dark` | 光线太暗，建议开灯或换个地方重拍 |
| `glare` | 页面有反光，换个角度重拍 |

`pageCutOff` 怎么置位见 8.3。样例：`qualityHints`（5 例：单个、两个、全开、全关）。

### 8.7 评测指标（只在评测里用，`tool/VisualMetrics.swift`；App 不需要移植，写在这里是为了安卓端要做同样的自测时有依据）

#### 8.7.1 `inkAndBackground(truth, src, maps, fillLog) → (bg, ink)`

输入：真值（页面四角 + 可选弯边中点，`PhotoTruth.pageMap()`）、照片 `src`、输出页映射 `maps`（`pageMaps`，转正页坐标 → 照片）、`fillLog`（`ScanResult.fillLog`：`mask` 分析图 `w×h`、`map` 填色时的页面映射）。
1. `poly = outline(真值映射, 60)`（每边 60 段）；照片网格 3 像素一格，`gw = srcW/3`、`gh = srcH/3`；`inside` = 格中心 `((i+0.5)·3, (j+0.5)·3)` 在 `poly` 里；`paper` = 这些格取样点 `L[(j·3+1)·srcW + i·3+1]` 的第 90 百分位。
2. `covered` = `inside` 格的中心落在任一 `outline(maps[k], 40)` 里。
3. 有 `fillLog`：对每个填色格 `(x, y)`（`f.w×f.h`）取 3×3 个子点 `p = f.map.point((x + (sx+0.5)/3)/f.w, (y + (sy+0.5)/3)/f.h)`；**只有中心子点（sx = sy = 1）计数**：`n += 1`；若 `p` 在照片内、不在 `poly` 内、且该格没被填 → `bgN += 1`。所有子点里被填的，标记照片格 `filled[Int(p.x)/3, Int(p.y)/3]`（范围内才标）。
4. 墨：每格取样值 `cell`；`mx2` = 先横后竖 ±5 格的最大值；墨 = `cell < 0.6·mx2 && mx2 > 0.5·paper`；只数 `inside` 且离 `poly` 的距离 ≥ `0.02·真值页高`（`mappedSize(真值映射).h`）的格。`inkN` 总数；`miss` = 墨格里 `!covered || filled` 的个数。
5. 返回 `bg = bgN / n`（`n = 0` 时 0）、`ink = miss / inkN`（`inkN = 0` 时 0）。
合成样例：能做（`r7-photo.png` + 一个 `PhotoTruth` + 两个 `QuadMap`），`functions-r7.json › inkAndBackground`，4 个 case：无 fillLog、填白盖背景条、填白盖到墨、背景条没填。

#### 8.7.2 `bandDirt(img) → [Double]`

`fd = trimFlattened(img, notPage: nil, gutterSide: −1).frameDepth`；`jr = junkStripEvidence(img, frameDepth: fd)`（其余参数默认）；每边：`!evidence` → −1；`lines[s] == nil` → 0；否则 `max(0, a + 0.5·b)`（页面比例，边带中点处的垃圾条深度）。校准记录：按规划会话字面定义（白行上非纸白像素比例）在 02、10、13、14 上 0.12–0.25，03、23 的“脏”来自下边出血画，分不开，所以改成“在输出上重跑取证、看还剩多深的垃圾条”。
注意：这个指标靠**所有簇都暗**才出线，所以填白只盖了一部分的残条（样例 `after-fill`）报 0；它不是“这条边绝对干净”的证明，见 8.10。
样例：`bandDirt`（4 例）。

#### 8.7.3 `lineDeviations(img) → [Double]`

最外一圈长画格线逐段拟直线的最大偏离，每条一个值（‰ 页高）。
1. `(w, h) = fitLongSide(img, 1000)`；`L = areaResize(luma)`；`P = percentile(每 3 个取一个, 0.9)`；墨 = `L < 0.5·P`。
2. 竖线、横线各一遍（`transpose`：横线把图转置后当竖线做；`W`、`H` 是转置后的宽高）。起点：`x0` 从 0 起步长 2，`y0` 从 0 到 `H−1`，`ink(x0, y0)`、没被 `used` 标过、且是竖向墨段的顶端（`y0 == 0 || !ink(x0, y0−1)`）。
3. 追线：`cx = x0`，`y = y0`，`gap = 0`；`while y < H && gap ≤ 3`：`ix = round(cx)`；在 `x ∈ [ix−2, ix+2]`（钳边）里按从左到右找第一个 `ink(x, y)` 的格，向左右各扩张到墨末端（最多 10 格），墨宽 `b − a + 1 ≤ 8` 才算一个点（> 8 当大块黑，换下一个 `x` 继续找）；找到：`cx = (a+b)/2`、记点 `(y, cx)`、`gap = 0`、若该点已被 `used` 则 `overlap += 1`、标 `used`；没找到 `gap += 1`；`y += 1`。（第 9 轮撤回了第 8 轮的“跨 2.5% 页高空档”，跨空档会接到别的线上。）
4. 保留条件（全部要满足）：点数 ≥ `0.25·H`；拟线 `x = mx + b·(y − my)` 的斜率 `|b| ≤ 0.05`；一侧 6 像素处是纸（`L ≥ 0.8·P`）的点占比 ≥ 0.7；`overlap < 0.3·点数`（不是同一条线被追了第二遍）；线在离边 35% 以内（`distEdge = 线靠近的那条边的距离 ≤ 0.35·W`）；朝外一侧（离页边近的那侧）6 像素处是纸的点 ≥ 0.7·点数；线和页边之间（去掉最外 3%）每隔 2 像素取样 ≥ 85% 是纸（`L ≥ 0.8·P`）。（第 7 轮校准：13 号高的椭圆对白框被当成 43‰ 的弯线；对白框、人物轮廓不会贴着白边。）
5. 偏离 = 各点到拟线的距离最大值（像素）；`dev / h · 1000`（**除以未转置的 `h`**，即缩放后图像的高）。按发现顺序（竖线在前、横线在后；同一遍里 `x0` 升序、`y0` 升序）放进数组。
样例：`lineDeviations`（`r7-lines.png`：左线弯 6.25‰、右线和上下线直、页中线和斜线不算）。

### 8.8 已关掉的实验开关，以及为什么

| 开关 | 现值 | 原因 |
|---|---|---|
| `gutterClip` | `false` | 书沟几何夹在干净页 02 上会填掉 5% 页面、缺墨 0.1% → 2%：本地检出的书沟边太直太紧，而 UVDoc 展开的页边本来就比它宽几个像素，夹下去全是真页面。**但**：12-10 11:16 流水线里这一处加了注释“第 9 轮修：`d.quad` 是工作图坐标，页面映射是原图坐标（第 7 轮在 02 上填掉 5% 就是这个比例错了）”，并改成 `quad.scaled(s)`、容差按原图尺寸；修后有没有重新在 02 上评测，写本文件时**未确认**，关它的理由可能只是那个比例错。函数是纯函数，样例照给，默认不走。 |
| `junk.frameAsJunkClusters` | `1_000_000`（= 关） | 想法：页厚线、书沟折线本身会被画格线检测当成“外框”，如果这条“外框”穿过 ≥ N 个白行簇（真外框到白缝就断）就当垃圾。第 9 轮发现 07 右（页厚线，6 簇）和 18 右（真外框，7 簇）**白行证据分不开**，开着 18 缺墨 +2.05%。第 9 轮同时加了 `frameAsJunkAllowed`（被画面裁掉的边不许这样做）和 `frameAsJunkMaxDepth`（外框须在 4% 以内），仍不够，于是用 1_000_000 把整个分支关掉。代码和参数都留着，样例 `frame-as-junk-on` / `frame-as-junk-not-allowed` 测它。 |
| `junk.edgeWalk` | `0.0` | 每簇内沿从 J 往里走到第一个白位置：走 1.5% 会抹掉 13 号右下出血画（一簇走进灰色画里，拟出来的线填了 3.5% 页面），改 0 = 只填到 J+1 附近。代价：宽度不一的垃圾条（斜的页厚线）填不满，见 8.4.3 的 `y=400` 例子。 |
| `fingerInpaintMax` 以外的大块 | 保留 | 压画面的大块（> 页面 1%）不补平，只提示重拍。 |
| `growCutOff`、`trimInsets`、`gutterTrim` | 关 | 见 7.2。 |

### 8.9 对拍样例 `functions-r7.json`

生成：`bin/scan fixtures-r7 [输出目录]`（默认 `fixtures/`）。全部程序合成，输入图是 PNG（样例里的结果都是从 PNG 读回后算的）。容差：Float 像素值 ≤ 0.5 灰度、均值 ≤ 0.05、Float 张量相对 1e-3；Double（线参数、面积比、偏离）相对 1e-6；掩膜、整数、布尔、字符串、哈希逐位一致。**掩膜哈希** = FNV-1a 64 位，逐字节（假 0、真 1），`h = 14695981039346656037`；`h ^= b; h = h &* 1099511628211`（`UInt64` 溢出相乘，Kotlin 用 `Long` 即可，无符号十六进制输出 16 位小写）。

| 键 | 测什么 | 输入 |
|---|---|---|
| `scanOptionsDefaults` | 8.1 的默认值快照 | 无 |
| `qualityHints` | 8.6 的文字和顺序 | 标志位在 JSON 里 |
| `junkStripEvidence`（10 例） | 贯通暗条 vs 只在画格行出现的框线、断一个白缝、少于 5 簇（常数线）、画格线护栏、`frameAsJunkClusters` 开/不许、`wobble = 0`、阴影下 `normalize` 开/关 | `r7-junk-{strip,frames,partial,few,shadow}.png`（300×420，生成方法在 `r7PanelPage` 注释） |
| `applyJunkFill` | 软边、`filled` 掩膜（count/bbox/hash）、两行 R 值、合成四边页 | `r7-junk-strip.png`；合成页写在 JSON 里 |
| `paperColor`（3 例） | p85 中位数、全黑页 | `r7-paper.png`、`r7-junk-strip.png` |
| `inpaintPushPull`（6 例） | 洞在中间、贴角、横贯、全洞、空掩膜、两个洞 | `r7-gradient.png` |
| `fillMaskSoft` | 高斯软边、`×2` 系数 | 合成页写在 JSON 里 |
| `gutterClipMask`（6 例） | 左、右、上书沟，画格线护栏，容差，无差别时全空 | 四边形和映射的角点写在 JSON 里 |
| `borderConnected`、`componentsOutside`、`pointInPolygon` | 4 邻接、边界保留、射线法边界行为 | 字符串图/多边形在 JSON 里 |
| `fillFingers`（12 例） | 白边指尖填、大块保留、小块补平、补平关、墨护栏开/关/纯白、`noFrameDepth` 4%/0（补平 / 保留）、裁过的页、混合 4 块 | `r7-finger-page.png`、`r7-finger-page-crop.png`；肤色矩形、皮肤色在 JSON 里 |
| `bandDirt`（4 例） | 暗条页、框线页、断缝页、填白后 | `r7-junk-*.png`、`r7-junk-strip-filled.png`（`applyJunkFill` 输出四舍五入存的） |
| `lineDeviations` | 弯线、直线、不算的线 | `r7-lines.png` |
| `inkAndBackground`（4 例） | 缺墨、未填背景、填白盖墨 | `r7-photo.png` + JSON 里的真值四角和映射 |

输入图 `r7-*.png` 一共 12 张，合计约 52 KB。**没有覆盖到的**：整条 `scanPhoto` 的 trim 段（8.2，需要整张照片和检测结果；`fx01…fx04` 整链样例走了这一段，但都没有手指、没有暗条，只检验“不出错、边缘有变化”）；8.3 的 `cutPage`（需要 `PageDetection`）；`junkStripEvidence` 的 `frameDepth` 来自 `trimFlattened` 的那部分只在 `bandDirt` 里间接测；`fillFingers` 的软边只有 `probes` 的几个点。

**旧样例 12-10 11 点用第 9 轮代码重新生成**（`bin/scan fixtures`、`bin/scan fixtures-r5`），变化：
- `functions.json`：无变化（字节相同）。
- `functions-r5.json`：只有 `batchPageAspect` 第二例的 `out`（少于 3 个返回 nil），旧文件是 `null`，现在是 `−1`（和第 7 章 7.7 写的“JSON 里写成 −1”一致）；其余字节相同。生成代码里 `?? −1` 当时被推成 `Double?` 装进 `Any`，同一份代码两次生成结果还不一样，已在 `FixturesR5.swift` 里改成 `as Double`。
- `fx02`、`fx03`、`fx04`：`expected.json`、`expected-warp.png`、`expected-output.png` 字节相同。
- `fx01-stripe-perspective`：`expected.json` 里 `paperLevel` 212 → 213、`shadingRange` 0.63469344 → 0.6347128（其余字段不变，角误差仍 ≤ 2.3 像素、输出尺寸 673×1010 不变）；`expected-warp.png` 四边附近变了（平均绝对差 0.97，最大 189；四边各 100 像素以内有差、中心 0 差）：条纹布背景上，第 7 轮起的边带填白和残块填色把页边条纹残留填成了纸白；`expected-output.png` 平均绝对差 0.17（最大 16）。**这三项的移植目标应以新文件为准。**

### 8.10 代码和注释对不上的地方、疑点

1. `ScanFill.swift` 文件头第 3 条写“每簇从 J 再往里走到第一个白位置”，而 `edgeWalk = 0` 时一步也不走（8.4.2 第 12 步）。源码里 `往里最多走 1.5%` 的注释同样过时；`if e > J + wob { e = J }` 永远不成立（上一步 `q` 的范围已限到 `J + wob`）。以代码为准。
2. `ScanTrim.swift` 里 `fillFingers` 的文档注释说“整块都在最外画格线以外的用纸色填掉、`frameDepth` nil 按 4%”；实际流水线传 `noFrameDepth = 0`（`noFrameFill`），并且填色时只填画格线以外的像素（8.5 第 5 步）。
3. `VisualMetrics.swift` 里 `lineDeviations` 的注释还写着“第 7 轮：允许跨过 2.5% 页高的空档”，紧接着一行说第 9 轮撤回了；代码已撤回（`gap ≤ 3`）。
4. `inkAndBackground`：`Int(p.x) / cs`（`VisualMetrics.swift` 331 行附近）对 −3 < p.x < 0 的点得 0（Swift 的 `Int()` 向零截断，再整除），会错标到第 0 列/行的格子；前面只拦了 `i < 0`。影响只在填色映射落在照片外一两个像素时，量级可忽略。
5. `bandDirt` 对“只盖了一部分的残条”报 0（样例 `after-fill`：暗条下部宽 15 像素而填白线约 12.3 像素，剩 3 像素宽的残条，`bandDirt` 却为 0）。因为取证要求所有簇都暗，上半簇被填白后就不成立了。指标会低估残留；这是指标的性质，不是移植要对的东西。
6. `fillFingers` 的墨图（`maxInkFrac != nil`）用裁后的 `page` 缩到 `skinW×skinH`，而 `skinFull` 是裁前坐标，`cropFraction ≠ (0,0,1,1)` 时两者错位。流水线只有 `trimInsets` 或 `gutterTrim` 打开才会裁，默认关，所以没出过问题；打开时第一个受影响的是 `np` 那次调用。
7. `ScanPipeline.swift`：`pageCutOff` 的容差（1%）和 `growCutOff` 的 `nearFrame`（2%）不一样；`pageCutOff` 的提示在 `postTrim` 之外，边带填白的 `cutPage` 在 `postTrim` 和 `junkFill` 之内。不算错，移植时别合并成一份。
8. `ScanPipeline.swift` 在写本章期间被别的会话改过（11:16：加了 `userQuad`/`ScanManual.swift`，`gutterClip` 那处改了坐标换算），本章 8.2 按 11:16 的源码写；`bin/scan-fx` 的最后一次编译在其后。以后再改，以源码为准。
9. 没编译 Kotlin、没在安卓上跑；本章的 Swift 结果都来自 `bin/scan-fx`（12-10 11 点，第 9 轮核心 + `FixturesR7.swift`）。**行为以样例和代码为准，Kotlin 端的数值一致性没验证。**


---

## 9. 手动调框（SPEC 6.4，12-10）

对象：`ScanManual.swift`（新：`userDetection`、`findPageQuad`、`PageQuadGuess`、`QuadGuessParams`）、`ScanPipeline.swift`（`ScanOptions.userQuad`、`keepDebug`；`scanPhoto` 里 `userQuad` 的三处）。现在共 15 个 Swift 文件。
用户原话：“还有一种办法就是允许手动对选框进行调整，类似扫描全能王那样，这样的话可能会比自动识别更加精准”。界面（拖角、放大镜、预览）由安卓/iOS 端做，核心只有下面这些。
对拍样例：`functions-manual.json` 和 `manual-*.png`（10 张，约 3 MB），由 `tool/FixturesManual.swift` 生成（`bin/scan fixtures-manual`，见 9.6）。
写法同前：只写代码里有的；行号不列；注释和代码不一致时以代码为准。

### 9.1 接口

编辑页的两步：
1. **`findPageQuad(src, options, params) → PageQuadGuess`**：只找框、不出图。给编辑页画初始框，并告诉界面要不要提醒用户调（9.4）。
2. 用户拖完角后：**`scanPhoto(src, options)`，`options.userQuad = 用户的四角`**，出图。

`userQuad` 的约定（容易错，逐条核）：
- 类型 `Quad(tl, tr, br, bl)`，四个 `Pt`（Double）。
- **坐标系：原图像素的连续坐标**（`src` 的像素，EXIF 转正之后的照片，不是工作图，也不是转正后的页面）。像素 (i, j) 占 [i, i+1)×[j, j+1)，见约定 2。界面上拖的点要换到这个坐标。
- **顺序：照片方位**。按照片上的位置排：左上、右上、右下、左下；**不是**“页面内容的左上”。照片横着拍或倒着拍时，页面的第一个角不一定是 `tl`。评测里 `photoOrderQuad` 的排法：取 `x + y` 最小的是 `tl`、最大的是 `br`，`x − y` 最大的是 `tr`、最小的是 `bl`。
- 可以在画面外（页面被画面裁掉时用户拖到画面边上），样例里夹到 `[0, 宽]×[0, 高]`。
- **方向：不由 `userQuad` 决定**。`orientationOverride`（`Int`，转正后页面要顺时针转几个 90°）给了就直接用，否则照旧按“框内页面的小图识字判方向”（`decideOrientation`）。编辑页如果自己知道方向，应当传。样例全部传 `orientationOverride = 真值方向`（0–3），`read` 回调返回空数组，不接模型（`model = nil`），`focal35 = nil`。
- `findPageQuad` 返回的 `quad` 同样是原图坐标、照片方位，可以直接当初始 `userQuad` 传回（样例 `user-from-findPageQuad`）。

### 9.2 `scanPhoto` 里 `userQuad` 的三处

**① 跳过找框，但借用自动检测的掩膜**（`detect` 一段）：
`det = detectPage(work)` **照跑一遍**（自动检测不省）；然后 `if userQuad != nil { det = userDetection(userQuad.scaled(1/s), base: det, workW: ww, workH: wh) }`。`s = 原图宽 / 工作图宽`，所以 `userDetection` 收到的是**工作图坐标**的四角。（自动检测没找到页面时 `det` 为 nil，`base` 就是 nil，照样出 `userDetection`。）

`userDetection(q, base, workW, workH) → PageDetection`：
- 四条边：`side(a, b) = SideFit(curve: .straight(a, b), support: 1, border: onFrame(a, b), curved: false)`。上 `c[0]→c[1]`，右 `c[1]→c[2]`，**下 `c[3]→c[2]`**（左下到右下），**左 `c[0]→c[3]`**（左上到左下）。`c` = `q.corners`。曲线的两个点就是端点，`curve.points.count == 2`。
- `onFrame(a, b)`：`tol = 0.01·max(workW, workH)`；`(a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > W − tol && b.x > W − tol) || (a.y > H − tol && b.y > H − tol)`（严格不等号；**两个端点都要靠同一条画面边**，只有一个端点靠不算）。和 8.3 的 `cutPage` 是同一个判法。
- 其余字段：`quad = q`、`coarse = q`、`score = 1`、`sideScores = [1,1,1,1]`、`extensionPenalty = 0`、`method = "user"`。
- 借用自动检测（`base != nil` 时）：只拷 `analysisSize`、`bgMask`、`mainMask`、`skinMask`、`gutterSide`。没有 `base` 时是默认：`analysisSize = (0,0)`、掩膜空、`gutterSide = −1`。**四条边、score、method、sideScores 都不借**，即使自动检测是 `lines` 法、边是弯的。
- 后果（都是已有代码照常走，没有特判）：`pageMap()` 是 `QuadMap`（四边直）；柱面展平的弯度 `bow = 0` < `flattenMinBow`，不展平（`flattened = false`）；`quality.lowContrastBackground = (det.method == "lines" || det == nil)` 为假；`mainMask`、`skinMask` 照旧给 `np`、`skin`（8.2 第 1 步），所以邻页残条、手指照常填；书沟增益、`gutterClip` 用借来的 `gutterSide`；`pageCutOff` 看用户框的四边是否贴画面边（8.3，`border` 就是上面的 `onFrame`），**用户把框拖到画面边上，“没拍全”提示就保留**（样例 `cut-off`）。
- 深度展平：`model` 非 nil 时，`userQuad` 同样走 `uvCropRect(det.quad.scaled(s), …)`；**本章样例没带模型，带模型的手动框整条路径没验证**。

**② 硬边界：先裁后填**（`warp` 之后、trim 段之前，`options.userQuad != nil` 才做）：
1. `poly = userQuad.corners`（**原图坐标**，不是 `det.quad`）。
2. `(bw, bh) = fitLongSide(page.width, page.height, 400)`；对 `bw×bh` 个格子的中心 `((x+0.5)/bw, (y+0.5)/bh)`，过 `upright.point` 得原图点，`pointInPolygon(点, poly)` 为真的格子取外接矩形 `x0, x1, y0, y1`（含端点）。一个格子也没有就整段跳过（什么也不做）。
3. `u0 = x0/bw`、`u1 = (x1+1)/bw`、`v0 = y0/bh`、`v1 = (y1+1)/bh`。有任何一个 `u0 > 0 || v0 > 0 || u1 < 1 || v1 < 1` 才裁：`px0 = Int(u0·W)`、`py0 = Int(v0·H)`（`W`、`H` 是此时页面像素尺寸；`Int` 截断）；`pw = max(16, min(W − px0, Int(u1·W) − px0))`；`ph` 同理；`page = crop(page, px0, py0, pw, ph)`；`upright = SubMap(upright, u0, u1, v0, v1)`（用的是 `u0` 等比例，**不是**取整后的 `px0/W`；差在 1 个像素内）。
4. **填**：`(mw, mh) = fitLongSide(裁后页面, 400)`；`outside[y·mw + x] = !pointInPolygon(upright.point((x+0.5)/mw, (y+0.5)/mh), poly)`（用裁后的 `upright`）；有任何一个 `outside` 为真：`fillMaskSoft(&page, outside, mw, mh, paper: paperColor(page))`（软边，8.4.6；纸色 = 此刻页面的 p85 中位数，背景像素也在页面里，但只占高亮度的极少数）。
**什么时候真起作用**：本地路径（`QuadMap`，`userDetection` 四边全直）下，输出页的每个像素都来自框内，`outside` 为空、裁也不触发（样例里全部 `outsideSourceFrac = 0`、`outputSize` 由 `QuadMap` 的 `mappedSize` 定）。这一段是给**深度展平**（`GridMap` 会把页边外推到框外、UVDoc 把页边往里收或往外放）准备的硬边界：输出裁到框的外接矩形，框外的角落填纸白。**带模型的这条路没有样例、没验证**（9.6 “没覆盖到的”）。移植时照写，没有模型的安卓版先走本地路径时这一段是空操作，但别删。

**③ fill log**（trim 段）：`log = [Bool](tw·th)` 建好之后、边带填白之前：`userQuad != nil` 时，对每个 log 格子（`tw×th` 在裁后页面上）`!pointInPolygon(upright.point((x+0.5)/tw, (y+0.5)/th), userQuad.corners)` 就记真。作用：评测算“缺墨”“残留背景”时，框外的格子算“已填”，不算背景。本地路径下这个初始掩膜为空；样例里的 `fillLogFrac` 是整个 trim 段（连同后面的边带填白、残块和手指填色）记下的格子占比，框在页上时≈0–1%，框往外扩时变大（9.8 第 4 条）。

另：`gutterClip` 同一次改动里修了坐标：`quad: d.quad.scaled(s)`、`tol = gutterClipTol·max(原图宽, 原图高)`（见 8.2 第 5.5 步）。默认仍关。

### 9.3 `ScanOptions` 新字段

| 字段 | 默认 | 含义 |
|---|---|---|
| `userQuad` | `nil` | 9.1。 |
| `keepDebug` | `false` | 评测用：`ScanResult.debugPrefill`（补手指之前的页面）、`debugFingerMask`（压画面的肤色块掩膜，分析图尺寸）。`FingerResult.contentMask` 也是为它加的。**不影响输出**，移植可不做。 |

### 9.4 `findPageQuad`

`findPageQuad(src, options = ScanOptions(), params = QuadGuessParams()) → PageQuadGuess`。`PageQuadGuess`：`quad`（原图坐标、照片方位）、`confidence`、`suggestAdjust`、`reasons: [String]`、`resizeMs`、`detectMs`（计时，不对拍）。

步骤：
1. 缩工作图（`fitLongSide(src, options.workLong)`，面积平均）；`s = 原图宽 / 工作图宽`；`detectPage(work, options.detector)`。
2. 没找到页面：`quad` = 整张照片 `(0,0),(W,0),(W,H),(0,H)`，`confidence = 0`，`suggestAdjust = true`，`reasons = ["没找到页面"]`，返回。
3. 否则 `reasons` 按下面**这个顺序**依次追加（可以同时有几条）：
   1. **置信度**：`confidence = min(没贴画面边的各边的 support)`（`support` = 精修时有效点比例；四边都贴边时取 1）。`confidence < minConfidence`（0.15）→ `"四角置信度低"`。（`minConfidence = 0.15`：quad-1 校准——31 张里四角误差 > 35‰ 的 10 张有 6 张置信度 < 0.15，其余 4 张另有没拍全/背景接近的原因；0.5 会标 27/31。）
   2. **背景接近**：`d.method == "lines"`（自动检测退回直线法，说明没有和纸分得开的背景）→ `"背景和纸颜色接近"`。
   3. **手指压画面**：`d.skinMask` 非空且 `aw > 0`（`aw, ah = d.analysisSize`）：`qs` = `d.quad` 四角换到分析图坐标（`x·aw/工作图宽`）；`sm = componentsOutside(skinMask, aw, ah, polygon: qs)`（8.4.9）；`inner` = `qs` 四角向形心（四角坐标平均）收到 0.94（四边各往里收 3%）；数分析图格子（中心 `(x+0.5, y+0.5)`）：在 `qs` 里 `area += 1`；且 `sm ≠ 0` 且在 `inner` 里 `n += 1`；`area > 0 && n > fingerInside·area`（0.003）→ `"手指压画面"`。
   4. **没拍全**：`tol = 0.01·max(工作图宽, 工作图高)`；对 `d.quad` 的每条边（和 8.3 同样的判法）`sides[k].border || onFrame` 为真就追加 `"页面没拍全"` 并停（只加一次）。
4. `quad = d.quad.scaled(s)`；`suggestAdjust = !reasons.isEmpty`。

四种“建议调框”的原因（界面按字面提示，文字逐字）：`四角置信度低`、`背景和纸颜色接近`、`手指压画面`、`页面没拍全`，外加没找到页面时的 `没找到页面`。**合成样例触发了其中四种**（`没找到页面`、`背景和纸颜色接近`、`手指压画面`、`页面没拍全`）；`四角置信度低` 没触发（合成页边太干净，最低 0.62），**没有样例**。

`QuadGuessParams` 默认：`minConfidence = 0.15`、`fingerInside = 0.003`；`0.94`、`0.01` 是源码常数。

### 9.5 其它要注意的

- `userQuad` 路径下自动检测照跑，所以耗时不比自动少（只省了“找框不准要用户重拍”）。编辑页先 `findPageQuad` 再 `scanPhoto` 会检测两遍；样例没有省的办法。
- `outputSize` 由用户框的四边长决定（`QuadMap` 的 `mappedSize`），框往里收 2% 输出尺寸约小 4%（`flat`：510×736 → 490×706）。
- 框往外扩（比页面大）：框和页面之间的背景**不会**被去掉（它在框里），输出边缘有背景（`user-outward-3pct` 的 `edgeMean2pct` 是 160–225，不是 255）；这是硬边界的本意。
- 页面弯边（`bowed`）：用户框四边是直线，鼓出框外的页边直接不在输出里（`outsideSourceFrac` 为 0）；弯边的页里框内内容在 `QuadMap` 下会有轻微形变，没有柱面展平。

### 9.6 对拍样例 `functions-manual.json`

生成：`bin/scan fixtures-manual [输出目录]`（默认 `fixtures/`）。输入图是 PNG（无损，结果都从 PNG 读回后算）。场景用 `synthOne`（程序画的页：白纸、四个黑框画格、网点、灰块、文字）做透视、弯边、背景；`neighbor-strip`、`finger`、`no-background`、`cut-off` 在合成后又涂改。**不含用户照片**。

容差：四角、映射点 ≤ 1.5 像素（原图）；输出尺寸整数逐位一致；`outsideSourceFrac`、`fillLogFrac`、手指面积比 ≤ 0.01；`edgeMean2pct`、`means` ≤ 1.0 灰度；`confidence` ≤ 1e-3；布尔、字符串（`reasons`、`hints`、`detectionMethod`）逐位一致；两张 `*-expected.png` 逐像素平均绝对差 ≤ 2 灰度级。

键：
| 键 | 内容 |
|---|---|
| `quadGuessDefaults`、`scanOptionsDefaults` | 9.3、9.4 的默认值快照 |
| `userDetection`（6 例） | 四边 `border`、曲线点、`support`/`score`/`sideScores`/`method`、借来的掩膜。`inside`：全假；`left-touching`；`top-and-right-cut`；`exactly-at-tol`（`<` 严格：x = 16 不算、下边 y = 1184 不算）；`one-endpoint-on-frame`（只有一个端点靠边不算）；`borrow-masks`（只借 `analysisSize`、三个掩膜、`gutterSide`，其余按用户框重算，`method` 变 `user`） |
| `scenes`（7 个） | 每个：`image`、`photoSize`、`workLong`、`orientationQuarters`、`truthQuad`、`findPageQuad`（四角、置信度、`suggestAdjust`、`reasons`、平均四角误差占对角线比例）、`runs`（5 次 `scanPhoto`） |
| `findPageQuadBlank` | 全灰 200×300 的照片：没找到页面 → 整张照片的框、置信度 0、`["没找到页面"]` |
| `files` | 本样例生成的 PNG 清单 |

每个场景的 5 次 `runs`（`label`）：`auto`（不给 `userQuad`，自动框）；`user`（真值四角，夹到画面内）；`user-shrink-2pct`（四边各往里收 2%）；`user-outward-3pct`（往外扩 3%）；`user-from-findPageQuad`（`findPageQuad` 的结果当用户框）。每次记：`userQuad`、`outputSize`、`orientationQuarters`、`detectionMethod`（`user`/`region`/`lines`）、`detectionQuad`（工作图坐标）、`detectionBorder`、`quality`（`pageCutOff`、`fingerOverContent`、`lowContrastBackground`、`hints`）、`fingerArea`、`fingerContentArea`、`fingerInpainted`、`edgeMean2pct`（输出最外 2%——`max(1, Int(0.02·高))` 行、`max(1, Int(0.02·宽))` 列——的亮度均值，上右下左；亮度 = 0.299R + 0.587G + 0.114B）、`means`（输出 RGB 均值）、`isGray`、`outsideSourceFrac`（输出 60×80 个格子的中心过 `pageMaps[0]` 回原图，不在用户框里的比例；`auto` 没有）、`fillLogFrac`、`fillLogSize`、`keypoints`（输出页坐标 `(u, v)` 过 `pageMaps[0]` 得到的原图点：四角、中心、`(0.25, 0.75)`、`(0.9, 0.1)`；转正后的页面，所以旋转场景里 `(0,0)` 不是照片的左上）。

| 场景 | 要点 |
|---|---|
| `flat` | 平的页，`workLong = 1600`（工作图 = 原图，s = 1）。`user` 510×736，`shrink2` 490×706，`outward3` 541×779（fillLogFrac 8%）。**另存 `manual-flat-shrink2-expected.png`**（`user-shrink-2pct` 的输出，逐像素对拍） |
| `bowed` | 上下边鼓起；转 1 次；`workLong = 480`（照片 960×720，s = 2，检验工作图→原图的换算）。`user` 563×789（`auto` 610×839：用户框四边直，页边鼓出的部分在框外被裁掉） |
| `neighbor-strip` | 邻页窄条。`auto` 把窄条也框进去（`findPageQuad` 误差 16.7‰，输出左边亮度 207）；`user` 框在页上，左边缘 255（窄条被填白）。**另存 `manual-neighbor-strip-shrink2-expected.png`** |
| `low-contrast` | 白桌面、转 3 次。`auto` 找到画面顶边（y = 1，误差 42.6‰，提示没拍全），`user` 不受影响（`hints` 为空） |
| `no-background` | 页面外涂成纸色：`auto` 用 `lines` 法（`lowContrastBackground` 真，提示“背景和纸颜色太接近…”）；`findPageQuad` 报 `背景和纸颜色接近`；`user` 不再有这条提示 |
| `finger` | 肤色胶囊从左边伸进页面约 10%；`findPageQuad` 报 `手指压画面`；`fingerContentArea` ≈ 0.8% ≤ 1%，被扩散补平（`fingerInpainted = 1`），不出 `fingerOverContent` |
| `cut-off` | 照片右 20% 裁掉，页面右边被画面边框切掉；`findPageQuad` 报 `页面没拍全`（置信度 0.62）；`user` 框夹到画面右边框上，`pageCutOff` 仍为真 |

**没覆盖到的**：带 UVDoc 模型的手动框；弯边页的弯曲用户框（`userDetection` 只有直边）；`findPageQuad` 的 `四角置信度低`；用户框在画面外很远处；`orientationOverride = nil` 时在框内页面上识字判方向；耗时。

### 9.7 评测命令（`tool/Extra.swift`、`tool/EvalRun.swift`）

`round` 的新参数、`quadtest`：见 README 命令表。`--user-quad` 用真值四角（`photoOrderQuad`）当用户框；`--quad-shrink X` 四边各往里收比例 `X`（0.02 = 2%，框 = 形心 + (1 − 2X)·(角 − 形心)；负数往外扩）。`quadtest` 只跑 `findPageQuad`，写 `rounds/<轮名>/quadtest.md`。

### 9.8 疑点（没改）

1. `findPageQuad` 的“页面没拍全”只看自动框的 `border`/`onFrame`，`low-contrast` 样例里这条提示是自动框把页边找到了画面顶边造成的（页面其实没被裁），属于误报。用户拖框后提示消失（`user` 的 `hints` 为空）。
2. 硬边界第 2 步用 `fitLongSide(…, 400)` 的格子找外接矩形：高分辨率输出上裁出的矩形和真框比最多差一个格（几个像素）；本地路径下裁不触发，只有深度展平时才有影响，没评测。
3. `userQuad` 与深度展平同时存在时，裁块用用户框外扩 5%；框很小或很歪时 UVDoc 的输入会很不一样，没评测过。
4. 框往外扩时（`user-outward-3pct`）`fillLogFrac` 升到 4%–17%，**不是**框外的格子（本地路径下没有），而是框里页面外那圈背景被“主块以外残块”填色（`fillFingers` np 那次）和边带填白填掉的格子；输出边缘亮度仍只有 160–225，说明背景只填了一部分（墨护栏、`noFrameFill = 0` 等会拦）。框外扩时残留背景由这两步而不是硬边界处理，评测看缺墨/残留背景要分开想。
