// Offline exercise of the exact JavaScript shared by hit testing and painting.
const fs = require("node:fs")
const assert = require("node:assert/strict")
const source = fs.readFileSync("androidApp/src/main/kotlin/com/jerreader/android/reader/ReaderBlockScript.kt", "utf8")
const functions = [...source.matchAll(/val (?:RUN|FUNCTION) = """([\s\S]*?)"""/g)].map(match => match[1])
assert.equal(functions.length, 2)
const run = new Function("Node", "getComputedStyle", "document", functions.join("\n") + "\nreturn readerTextRun")(
    { TEXT_NODE: 3, ELEMENT_NODE: 1 }, e => e.style, {})
const text = data => ({ nodeType: 3, data })
function element(tag, ...children) {
    const e = { tag, nodeType: 1, firstChild: children[0], style: { display: tag === "div" ? "block" : "inline" },
        textContent: children.map(c => c.data || c.textContent || "").join(""),
        matches(s) { return s.split(",").includes(this.tag) },
        closest(s) { return this.matches(s) ? this : this.parentElement?.closest(s) } }
    children.forEach((child, i) => { child.parentElement = e; child.nextSibling = children[i + 1] })
    return e
}
for (const writingMode of ["vertical-rl", "horizontal-tb"]) {
    const first = text("春の朝、"), tapped = text("ミナ"), last = text("は出かけた。")
    const p = element("p", text("第一章　朝の図書館"), element("br"), first,
        element("em", tapped), element("ruby", last, element("rt", text("よみ"))),
        element("br"), text("次の行"))
    p.style.writingMode = writingMode
    assert.deepEqual(run(p, tapped), [first, tapped, last])
    assert.deepEqual(run(p, last), [first, tapped, last])
    assert.equal(run(p, first).map(n => n.data).join(""), "春の朝、ミナは出かけた。")
    const body = text("Start")
    const div = element("div", element("h2", text("Heading")), body, element("p", text("Next")))
    div.style.writingMode = writingMode
    assert.deepEqual(run(div, body), [body])
    assert.deepEqual(run(div, text("unrelated")), [])
}
console.log("reader text runs: horizontal / vertical, BR, heading, ruby, emphasis and missing anchor passed")
