// Jerreader 2.10.0 拍照扫描参考实现 —— B 档：不带模型的柱面展平。
//
// 书页摊开时近似一个柱面，母线平行于书脊。照片里：
// - 页面的“头边/尾边”（垂直于书脊的那两条边）是弯的；
// - 每条母线在照片里是一条直线段，连接头边和尾边上对应的点；
// - 越靠书缝，页面越远离镜头，母线在照片里越短（透视），同样宽的纸在照片里被压窄。
// 展平 = 沿垂直书脊方向按真实弧长重新取样，并按真实长宽比定输出尺寸。
//
// 深度估计（针孔相机，焦距 f 像素、主点在画面中心）：母线真实长度 H 不变，照片里长度 h(v) = f·H/Z(v)，
// 所以 Z(v)/Z_ref = h_ref/h(v)。取最长的那条母线当参考（离镜头最近）。
// 母线中点在照片里的位置 m(v)，对应三维横坐标 X(v) = (m(v)−c)·Z(v)/f。
// 弧长 s(v) = ∫ |d(X, Y, Z)/dv| dv，以 Z_ref 为单位；页面真实宽 = s(1)，真实高 = H = h_ref·Z_ref/f。
// 平面倾斜（梯形）也满足这个模型（Z 线性变化），所以这一步同时替代了单应在这个方向上的透视校正。

import Foundation

/// 在已有映射（通常是带弯边的 CurvedQuadMap）上，沿 axis 方向按真实弧长重新参数化。
/// axis = 0：沿 u（书脊竖着，母线是 v 方向的线）；axis = 1：沿 v（书脊横着，母线是 u 方向的线）。
public struct CylinderMap: PageMap {
    public let base: PageMap
    public let axis: Int
    let table: [Double]        // 输出参数 t（等距 n 份）→ 原参数
    /// 真实长宽比（宽/高，按 base 的 u/v 方向）。
    public let aspect: Double
    /// 弧长相对“照片里直接量”的放大倍数，调试用。
    public let stretch: Double

    public init(base: PageMap, axis: Int, focal: Double, center: Pt, samples n: Int = 129) {
        self.base = base; self.axis = axis
        // 每个参数处母线的两端
        func ends(_ t: Double) -> (Pt, Pt) { axis == 0 ? (base.point(t, 0), base.point(t, 1)) : (base.point(0, t), base.point(1, t)) }
        var hs: [Double] = [], ms: [Pt] = []
        for i in 0..<n {
            let t = Double(i) / Double(n - 1)
            let (a, b) = ends(t)
            hs.append(a.dist(b)); ms.append(Pt.lerp(a, b, 0.5))
        }
        let href = hs.max() ?? 1
        // 三维点（以 Z_ref 为单位）：Z = href/h，X = (m − c)·Z/f
        var P3: [(Double, Double, Double)] = []
        for i in 0..<n {
            let z = href / max(1e-6, hs[i])
            P3.append(((ms[i].x - center.x) * z / focal, (ms[i].y - center.y) * z / focal, z))
        }
        var s = [0.0]
        for i in 1..<n {
            let d = (P3[i].0 - P3[i - 1].0, P3[i].1 - P3[i - 1].1, P3[i].2 - P3[i - 1].2)
            s.append(s[i - 1] + (d.0 * d.0 + d.1 * d.1 + d.2 * d.2).squareRoot())
        }
        let S = s[n - 1]
        let H = href / focal
        aspect = axis == 0 ? S / H : H / S
        // 照片里直接量的长度（母线中点连线）换算到同一单位，比一比
        var flat = 0.0
        for i in 1..<n { flat += ms[i].dist(ms[i - 1]) }
        stretch = S / max(1e-9, flat / focal)
        // 反查表：等弧长 → 原参数
        var tab: [Double] = []
        var k = 0
        for j in 0..<n {
            let target = S * Double(j) / Double(n - 1)
            while k < n - 2 && s[k + 1] < target { k += 1 }
            let span = s[k + 1] - s[k]
            let a = span > 1e-12 ? (target - s[k]) / span : 0
            tab.append((Double(k) + max(0, min(1, a))) / Double(n - 1))
        }
        table = tab
    }

    @inline(__always) func lookup(_ t: Double) -> Double {
        let f = max(0, min(1, t)) * Double(table.count - 1)
        let i = min(table.count - 2, Int(f)), a = f - Double(i)
        return table[i] * (1 - a) + table[i + 1] * a
    }

    public func point(_ u: Double, _ v: Double) -> Pt {
        axis == 0 ? base.point(lookup(u), v) : base.point(u, lookup(v))
    }
}

/// 焦距（像素）：EXIF 35mm 等效焦距 f35 换算，没有就按手机主摄常见的 26mm。
/// 等效焦距按对角线换算：f_px = f35 / 43.27 × 对角线像素。
public func focalPixels(width: Int, height: Int, focal35: Double?) -> Double {
    let diag = (Double(width * width + height * height)).squareRoot()
    return (focal35 ?? 26) / 43.27 * diag
}
