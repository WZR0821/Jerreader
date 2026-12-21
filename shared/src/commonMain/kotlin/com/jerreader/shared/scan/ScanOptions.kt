// Jerreader 2.10.0 拍照扫描 Kotlin 移植 —— ScanOptions（对应 Swift: ScanPipeline.swift 的 ScanOptions）。
//
// 第一段只放 findPageQuad / userDetection 用得到、并且类型都已定的字段；第二段补上三个参数组
// （enhance: EnhanceParams、trim: TrimParams、junk: JunkFillParams，类型在 ScanEnhance / ScanTrim / ScanFill）。
// 字段、默认值和 Swift 一一对应，不要改默认值。

package com.jerreader.shared.scan

class ScanOptions {
    var detector = DetectorParams()
    var enhance = EnhanceParams()
    var workLong = 1600
    var maxOutputLong = 3000
    var orientationLong = 1600
    var flatten = true
    /** 弯边离弦的最大距离超过边长的这个比例才做柱面展平（B 档），否则只做透视（A 档）。 */
    var flattenMinBow = 0.006
    var splitSpreads = true
    /** 日漫：跨页时右页在前。 */
    var rightToLeft = true
    var focal35: Double? = null
    var enhanceOutput = true
    /** 直接指定方向（转正后页面要顺时针转几个 90°），null 时自己判。 */
    var orientationOverride: Int? = null
    var deepFlatten = true
    var cropMargin = 0.05
    var maskCropBackground = false
    var growCutOff = false
    var preservePrintedEdges = false
    var postTrim = true
    var trimInsets = false
    var gutterTrim = false
    var gutterTrimMax = 0.04
    var trim = TrimParams()
    var junkFill = true
    var junk = JunkFillParams()
    var fingerInpaintMax = 0.01
    var gutterClip = false
    var noFrameFill = 0.0
    var fillFrameMax = 0.08
    var skinBorderOnly = true
    /** 手动调框：用户四角，原图连续坐标、照片方位（左上、右上、右下、左下）。 */
    var userQuad: Quad? = null
    var preparedDetection: PreparedPageDetection? = null
    var keepDebug = false
    var npMaxInk = 0.03
    var gutterClipTol = 0.004
    /** 页面长宽比（宽/高，转正后）。批内导入时传本批中位数；null 用这张自己的估计。 */
    var pageAspect: Double? = null
}
