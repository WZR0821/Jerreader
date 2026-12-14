// Jerreader 2.10.0 拍照导入：核心（Core/）里的值类型要跨线程传（后台处理 → 主线程界面），
// 核心文件内容不改（两端移植对照用），所以在这里补 Sendable 声明。这些类型都是纯值，没有共享可变状态。

import Foundation

extension Pt: @unchecked Sendable {}
extension Quad: @unchecked Sendable {}
extension PageQuadGuess: @unchecked Sendable {}
extension Plane: @unchecked Sendable {}
extension RGBImage: @unchecked Sendable {}
extension TextObservation: @unchecked Sendable {}
