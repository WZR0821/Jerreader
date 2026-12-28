package com.jerreader.android.reader

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Readium still lays out and scrolls every spine item. Only a horizontal drag
 * on a reflowable, paged, vertical chapter is taken away from its free flinger.
 * A native selection, slow press or second pointer belongs to WebView.
 */
internal class VerticalPageContainer(
    context: Context,
    private val page: () -> WebView?,
    private val blocked: () -> Boolean,
    private val rtl: () -> Boolean,
    private val onAligned: (WebView, Double) -> Unit,
    private val boundary: (Int) -> Unit
) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracked: WebView? = null
    private var tracker: VelocityTracker? = null
    private var revision = 0
    private var dragId = 0
    private var navigation = 0
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var consumed = false
    private var landOnLast = false
    private data class Cut(val url: String, val fraction: Double)
    private var lastCut: Cut? = null
    private var rotatingCut: Cut? = null

    /** Readium may restore the old pixel offset after the first resized frame. */
    fun preservePositionOnRotation() {
        rotatingCut = lastCut?.takeIf { !dragging && it.url == page()?.url }
    }

    var dragging = false
        private set
    /** 仿真翻页 (3.0.0 §9.5), asked first about every touch. */
    var paperTurn: ReaderPaperTurn? = null

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) rotatingCut = null
        val paperTook = paperTurn?.touch(e) {
            val stop = MotionEvent.obtain(e)
            stop.action = MotionEvent.ACTION_CANCEL
            super@VerticalPageContainer.dispatchTouchEvent(stop)
            stop.recycle()
        } == true
        if (paperTook) {
            release()
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            release()
            consumed = false
            if (!blocked()) tracked = page()
            if (tracked != null) {
                downX = e.x
                downY = e.y
                tracker = VelocityTracker.obtain()
            }
        }
        val web = tracked ?: return if (consumed) true else super.dispatchTouchEvent(e)
        tracker?.addMovement(e)
        val dx = e.x - downX
        val dy = e.y - downY
        val cancel = e.actionMasked == MotionEvent.ACTION_CANCEL || e.pointerCount != 1 || web !== page()
        if (!dragging) {
            if (cancel || blocked() || e.eventTime - e.downTime >= ViewConfiguration.getLongPressTimeout() ||
                abs(dy) > slop && abs(dy) >= abs(dx) || e.actionMasked == MotionEvent.ACTION_UP) {
                release()
                return super.dispatchTouchEvent(e)
            }
            if (e.actionMasked != MotionEvent.ACTION_MOVE || abs(dx) <= slop || abs(dx) < abs(dy) * 1.25f)
                return super.dispatchTouchEvent(e)
            landOnLast = false
            dragging = true
            consumed = true
            dragId++
            val stop = MotionEvent.obtain(e)
            stop.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(stop)
            stop.recycle()
            web.clipBounds = null
            web.evaluateJavascript(script("begin", dragId, 0.0, navigation), null)
        }
        if (cancel || e.actionMasked == MotionEvent.ACTION_UP) {
            tracker?.computeCurrentVelocity(1000)
            val speed = tracker?.xVelocity ?: 0f
            val step = if (cancel) 0 else pageDelta(dx, speed, web.width, resources.displayMetrics.density, rtl())
            release()
            if (web === page()) place(web, "release", step, dragId)
        } else {
            val fraction = (dx / web.width.coerceAtLeast(1)).coerceIn(-1f, 1f)
            web.evaluateJavascript("window.__jrPages?.drag($dragId,$fraction)", null)
        }
        return true
    }

    private fun release() {
        tracker?.recycle()
        tracker = null
        tracked = null
        dragging = false
    }

    fun beginNavigation() {
        navigation++
        reset()
    }

    fun reset() {
        revision++
        rotatingCut = null
        lastCut = null
        landOnLast = false
        release()
        removeCallbacks(align)
    }

    fun step(delta: Int): Boolean {
        val web = page() ?: return false
        if (!dragging) {
            // A pending alignment must not invalidate the boundary result
            // of an explicit page command before evaluateJavascript returns.
            removeCallbacks(align)
            landOnLast = false
            place(web, "step", delta)
        }
        return true
    }

    private val align = Runnable {
        if (!dragging && !blocked()) page()?.let { place(it, if (landOnLast) "last" else "align", 0) }
    }

    fun alignNow(settled: () -> Unit) {
        val web = page()
        if (web == null || dragging || blocked()) return settled()
        removeCallbacks(align)
        place(web, "align", 0, settled = settled)
    }

    fun alignSoon() {
        removeCallbacks(align)
        postDelayed(align, 240)
    }

    fun changedResource(fromEnd: Boolean, confirmingJump: Boolean) {
        // Wait for the new chapter's visible WebView. A later jump, change of
        // settings or touch invalidates an outstanding last-page placement.
        // An explicit jump already advanced navigation. Its delayed locator
        // must not invalidate the quote we just resolved on this resource.
        if (confirmingJump) reset() else beginNavigation()
        landOnLast = fromEnd
        alignSoon()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Padding can change the page size without resizing this container.
        val w = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        if (w <= 0 || h <= 0 || w == viewportWidth && h == viewportHeight) return
        viewportWidth = w
        viewportHeight = h
        alignSoon()
    }

    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }

    /** Readium has navigated to the spine item. Its text locator can still
     * point outside the visible vertical page. Resolve the quoted occurrence
     * on the displayed document and use the same page cuts as a finger turn. */
    fun revealQuote(before: String, highlight: String, after: String, settled: () -> Unit = {}) {
        if (dragging || blocked() || highlight.isBlank()) return settled()
        val web = page() ?: return settled()
        val quote = JSONArray().put(before.takeLast(48)).put(highlight).put(after.take(48)).toString()
        removeCallbacks(align)
        landOnLast = false
        place(web, "quote", 0, destination = quoteIndex(quote), settled = settled)
    }

    fun revealFragment(fragment: String, settled: () -> Unit) {
        if (dragging || blocked()) return settled()
        val web = page() ?: return settled()
        removeCallbacks(align)
        landOnLast = false
        place(web, "fragment", 0, destination = fragmentIndex(org.json.JSONObject.quote(fragment)), settled = settled)
    }

    /** Readium expresses progression in fractions of the whole spine
     * resource. Align a saved page to its own cut, not the previous full
     * viewport width, which may leave a different column at the front. */
    fun revealProgress(fraction: Double, settled: () -> Unit) {
        if (dragging || blocked() || !fraction.isFinite()) return settled()
        val web = page() ?: return settled()
        removeCallbacks(align)
        landOnLast = false
        place(web, "progress", 0, destination = "index=p.nearest(root.scrollWidth * ${fraction.coerceIn(0.0, 1.0)});", settled = settled)
    }

    /** Exactly this page of the chapter on screen, however often it is asked for. */
    fun revealPage(index: Int) {
        val web = page() ?: return
        if (dragging) return
        removeCallbacks(align)
        landOnLast = false
        place(web, "progress", 0, destination = "index=$index;")
    }

    // Only clip the incomplete column at either edge. The text, anchor IDs,
    // WebView dimensions and Readium's progression scale remain unchanged.
    private fun place(
        web: WebView,
        action: String,
        delta: Int,
        id: Int = 0,
        destination: String? = null,
        settled: (() -> Unit)? = null
    ) {
        val ticket = ++revision
        val resource = web.url
        if (action != "align") rotatingCut = null
        val rotation = rotatingCut?.takeIf { it.url == resource }?.fraction
        web.evaluateJavascript(script(action, id, delta.toDouble(), navigation, destination, rotation)) { value ->
            try {
                if (ticket != revision || dragging || page() !== web || resource != web.url) return@evaluateJavascript
                val result = runCatching { JSONArray(value) }.getOrNull() ?: return@evaluateJavascript
                if (action == "last") landOnLast = false
                val edge = result.optInt(0)
                val left = result.optDouble(1, 0.0)
                val right = result.optDouble(2, 1.0)
                web.clipBounds = if (left >= 0 && right <= 1 && right > left && (left > 0 || right < 1))
                    Rect((web.width * left).roundToInt(), 0, (web.width * right).roundToInt(), web.height) else null
                if (edge != 0 && edge == delta) boundary(edge)
                else result.optDouble(5).takeIf { it in 0.0..1.0 }?.let { fraction ->
                    if (resource != null) lastCut = Cut(resource, fraction)
                    onAligned(web, fraction)
                }
            } finally {
                settled?.invoke()
            }
        }
    }

    companion object {
        // Some converted books put only a hidden landmarks navigation in a
        // separate spine item. Do not skip a cover, a blank page inserted by
        // the publisher, or a visible TOC sharing that document.
        val hiddenNavigationOnly = """
            (() => {
              const body = document.body;
              if (!body || body.children.length !== 1) return false;
              const nav = body.firstElementChild;
              if (!nav.matches('nav[hidden]') || getComputedStyle(nav).display !== 'none') return false;
              return Array.from(body.childNodes).every(n =>
                n === nav || n.nodeType === Node.COMMENT_NODE ||
                (n.nodeType === Node.TEXT_NODE && !n.data.trim()));
            })()
        """.trimIndent()

        fun pageDelta(dx: Float, velocity: Float, width: Int, density: Float, rtl: Boolean): Int {
            if (width <= 0) return 0
            val committed = abs(dx) >= width * 0.33f ||
                (abs(dx) >= 18 * density && abs(velocity) >= 650 * density && dx * velocity > 0)
            return if (!committed) 0 else if ((dx > 0) == rtl) 1 else -1
        }

        // Chromium has no horizontal column-axis for vertical-rl. Measure text
        // rects in progression order, choose cuts between columns, and retain the
        // nominal cut as well as the actual (clamped) last scroll position.
        // Never rewrite the page or create a DOM selection. Whitespace may
        // differ between Readium's search index and a document with ruby.
        // An empty anchor before a heading can have zero height. On a
        // vertical page it is the column coordinate, not its height, that
        // locates it. Use the first rendered rect rather than the union of
        // all the columns of a section.
        private fun fragmentIndex(id: String) = """
            const marker=document.getElementById($id) || document.getElementsByName($id)[0];
            if(marker===body || marker===document.documentElement) {
              // Some NCX links identify the body of a whole chapter.
              index=0;
            } else {
              if(!marker || !body.contains(marker)) return null;
              const r=marker.getClientRects()[0] || marker.nextElementSibling?.getClientRects()[0];
              if(!r) return null;
              // A block can span many pages. A fragment targets the start
              // of that block in the document's writing direction.
              const leading=sign<0?r.right:r.left;
              index=pageOf(r.width>w ? {left:leading,right:leading} : r);
            }
        """.trimIndent()

        /** Readium resolves quotes against textContent, which includes ruby readings.
         * Use the same base-text match in either direction, then delegate movement
         * in horizontal books to the navigator's own position function. */
        fun horizontalQuote(before: String, text: String, after: String, scroll: Boolean): String {
            val quote = JSONArray().put(before.takeLast(48)).put(text).put(after.take(48)).toString()
            return """
                (() => {
                  const body=document.body, root=document.scrollingElement;
                  if(!body || !root || !window.readium?.scrollToPosition) return null;
                  if(/^(vertical|sideways)/.test(getComputedStyle(body).writingMode)) return null;
                  ${quoteRange(quote)}
                  if(r.left>=0 && r.right<=innerWidth && r.top>=0 && r.bottom<=innerHeight) return true;
                  const fraction=$scroll ? (scrollY+r.top)/Math.max(1,root.scrollHeight)
                    : Math.abs(scrollX+(r.left+r.right)/2)/Math.max(1,root.scrollWidth);
                  window.readium.scrollToPosition(Math.max(0,Math.min(1,fraction)));
                  return true;
                })()
            """.trimIndent()
        }

        private fun quoteIndex(quote: String) = quoteRange(quote) + "\nindex=pageOf(r); requestedAnchor=target; requestedOffset=base+offset;"

        private fun quoteRange(quote: String) = """
            const clean=s=>s.replace(/\s+/g,'').toLowerCase();
            const [before,needle,after]=$quote.map(clean);
            if(!needle) return null;
            const walker=document.createTreeWalker(body,NodeFilter.SHOW_TEXT);
            const runs=[],parts=[];
            let length=0,rawLength=0;
            for(let node=walker.nextNode();node;node=walker.nextNode()){
              if(node.parentElement.closest('style,script,rt,rp,[hidden]')) continue;
              const value=clean(node.data);
              if(!value) continue;
              runs.push([length,node,rawLength]);parts.push(value);length+=value.length;rawLength+=node.length;
            }
            const text=parts.join('');
            let best=-1,where=-1,tie=false;
            for(let at=text.indexOf(needle);at>=0;at=text.indexOf(needle,at+1)){
              let left=0,right=0;
              while(left<before.length && before[before.length-left-1]===text[at-left-1]) left++;
              while(right<after.length && after[right]===text[at+needle.length+right]) right++;
              if(left+right>best){best=left+right;where=at;tie=false;}
              else if(left+right===best) tie=true;
            }
            if(where<0 || tie) return null;
            const [start,node,base]=runs.reverse().find(([start])=>start<=where);
            let pos=0,offset=0;
            for(const ch of node.data){
              if(pos===where-start && clean(ch)) break;
              pos+=clean(ch).length;
              offset+=ch.length;
            }
            if(offset>=node.length) return null;
            const target=document.createRange();
            target.setStart(node,offset);target.setEnd(node,offset+(node.data.codePointAt(offset)>65535?2:1));
            const r=target.getBoundingClientRect();
            if(!r.width || !r.height) return null;
        """.trimIndent()

        private fun script(
            action: String, id: Int, delta: Double, navigation: Int,
            destination: String? = null, rotation: Double? = null
        ) = """
            (() => {
              const body=document.body, root=document.scrollingElement;
              if (!body || !root || !innerWidth || document.readyState==='loading') return null;
              const style=getComputedStyle(body), mode=style.writingMode;
              if (!/^(vertical|sideways)/.test(mode)) return null;
              const sign=mode.endsWith('rl') ? -1 : 1, w=innerWidth, end=Math.max(0,root.scrollWidth-w);
              const here=()=>Math.max(0,Math.min(end,sign*scrollX));
              const move=x=>window.scrollTo({left:sign*x,top:scrollY,behavior:'instant'});
              const key=[location.href,mode,w,innerHeight,end,style.fontSize,style.lineHeight,style.fontFamily].join('|');
              const action='$action', delta=$delta, navigation=$navigation;
              let p=window.__jrPages;
              // The old pixel offset can become the very end of the chapter
              // on rotation. A live Range follows the same character through
              // layout, without selecting or modifying any publication text.
              const rotation=$rotation;
              const reflow=action==='align' && p?.navigation===navigation && (p.key!==key || rotation!==null);
              const priorOffset=reflow ? p.quoteOffset : null;
              let anchor=reflow && p.anchor?.startContainer.isConnected ? p.anchor : null;
              // Search decorations can replace text nodes, collapsing a live
              // Range. Recreate it from the base-text offset on a resize.
              if(Number.isInteger(priorOffset)) {
                const walker=document.createTreeWalker(body,NodeFilter.SHOW_TEXT);
                let remaining=priorOffset;
                for(let n=walker.nextNode();n;n=walker.nextNode()) {
                  if(!n.data.trim() || n.parentElement.closest('style,script,rt,rp,[hidden]')) continue;
                  if(remaining>=n.length) { remaining-=n.length; continue; }
                  anchor=document.createRange();
                  anchor.setStart(n,remaining);
                  anchor.setEnd(n,remaining+(n.data.codePointAt(remaining)>65535?2:1));
                  break;
                }
              }
              if (!p || p.key!==key) {
                const bands=[], pos=here();
                let hasText=false, completeText=true;
                function add(r,node=null) {
                  if (r.width<1 || r.height<1 || r.width>w || r.bottom<=0 || r.top>=innerHeight) return;
                  const x=pos+(sign<0?w-r.right:r.left);
                  if (x+r.width>0 && x<w+end) bands.push([x,x+r.width,node]);
                }
                if (end>0) {
                  const walker=document.createTreeWalker(body,NodeFilter.SHOW_TEXT), range=document.createRange();
                  let count=0;
                  for(let n=walker.nextNode();n;n=walker.nextNode()) {
                    if (++count>30000) { completeText=false; break; }
                    if (!n.data.trim() || n.parentElement.closest('style,script,rp')) continue;
                    const annotation=n.parentElement.closest('rt');
                    hasText=true;
                    range.selectNodeContents(n);
                    for(const r of range.getClientRects()) {
                      if(r.width>w || r.top>=innerHeight || r.bottom<=0) completeText=false;
                      // Measure each reading in its own column. A single
                      // bounding box for wrapped ruby spans several columns.
                      add(r,annotation?null:n);
                    }
                  }
                  for(const n of body.querySelectorAll('img,svg:not([aria-hidden])')) add(n.getBoundingClientRect());
                }
                bands.sort((a,b)=>a[0]-b[0]);
                const cols=[];
                for (const r of bands) {
                  const prev=cols[cols.length-1];
                  // Chromium includes leading in vertical text rects. At
                  // larger sizes adjacent 43px columns overlap by >1px, and
                  // a reading may extend a few px into the preceding column.
                  const overlap=prev ? prev[1]-r[0] : 0;
                  if (prev && overlap>Math.min(prev[1]-prev[0],r[1]-r[0])*.25 && r[1]-prev[0]<w*.5)
                    prev[1]=Math.max(prev[1],r[1]);
                  else cols.push(r.slice());
                }
                // A solitary cover image can overflow by the Readium gutter.
                // That strip is not a second text column. Clamping a second
                // cut to the small overflow clips almost the entire cover.
                const singleImage=!hasText && body.querySelectorAll('img,svg:not([aria-hidden])').length===1;
                // A title set inside nested writing modes may reserve an
                // extra viewport of empty table width. Only discard trailing
                // space after a complete scan of a text-only document.
                const textOnly=hasText && completeText &&
                  !body.querySelector('img,svg,video,canvas,object,iframe,math,picture');
                const cuts=[0];
                let i=0;
                while(!singleImage && cuts[cuts.length-1]<end-.5 && cuts.length<20000) {
                  const a=cuts[cuts.length-1], b=a+w;
                  while(i<cols.length && cols[i][1]<=b-.5) i++;
                  if(i===cols.length && cols.length && cols[i-1][1]<=b && (end<=a+w || textOnly)) break;
                  let cut=b;
                  if(i<cols.length && cols[i][0]<b+1 && cols[i][0]>a+w*.45) {
                    const prev=i?cols[i-1][1]:a;
                    cut=Math.min(b,Math.max(cols[i][0]-4,(prev+cols[i][0])/2));
                  }
                  if (Math.min(end,cut)-a<1) break;
                  cuts.push(cut);
                }
                p=window.__jrPages={key,cuts,at:i=>Math.min(end,cuts[i]),active:null};
                // Find the first complete text column, then the first
                // character on that column even in a long, wrapped paragraph.
                p.remember=index=>{
                  const start=cuts[index], limit=cuts[index+1]??(end+w);
                  const band=bands.find(([x,y,node])=>node && x>=start-.5 && y<=limit+.5);
                  if(!band) return null;
                  const node=band[2], point=document.createRange();
                  if(!node.isConnected || !node.length) return null;
                  let lo=0,hi=node.length-1;
                  while(lo<hi){
                    const mid=(lo+hi)>>>1;
                    point.setStart(node,mid);point.setEnd(node,mid+1);
                    const r=point.getBoundingClientRect();
                    const x=here()+(sign<0?w-r.right:r.left);
                    if(x<start-.5) lo=mid+1; else hi=mid;
                  }
                  point.setStart(node,lo);point.setEnd(node,lo+1);
                  return point;
                };
                p.nearest=(x=here())=>{
                  let at=0;
                  for(let k=1;k<cuts.length;k++) if(Math.abs(p.at(k)-x)<Math.abs(p.at(at)-x)) at=k;
                  return at;
                };
                p.drag=(id,dx)=>{
                  if(p.active!==id) return;
                  move(Math.max(0,Math.min(end,p.at(p.start)-sign*dx*w)));
                };
              }
              if(action==='begin'){p.start=p.nearest();p.active=$id;return null}
              if(action==='release' && p.active!==$id) return null;
              const from=action==='release'?p.start:p.nearest();
              p.active=null;
              let index=action==='last'?p.cuts.length-1:from+delta;
              function pageOf(r){
                const centre=here()+(sign<0?w-(r.left+r.right)/2:(r.left+r.right)/2);
                let i=0;
                while(i+1<p.cuts.length && p.cuts[i+1]<=centre) i++;
                return i;
              }
              let requestedAnchor=null,requestedOffset=null;
              ${destination.orEmpty()}
              if(action==='align' && Math.abs(p.at(from)-here())>1 && p.at(from)>here()) index=Math.max(from-1,0);
              let restored=false;
              if(anchor){
                const r=anchor.getBoundingClientRect();
                if(r.width && r.height){
                  index=pageOf(r);
                  restored=true;
                }
              }
              // Keep a real search character ahead of the approximate cut.
              // Page zero is exact even if closing a selection replaced its text node.
              if(rotation!==null && (!restored || (rotation===0 && !Number.isInteger(priorOffset)))) {
                index=p.nearest(root.scrollWidth*rotation);
                restored=false;
              }
              const edge=index<0?-1:index>=p.cuts.length?1:0;
              index=Math.max(0,Math.min(p.cuts.length-1,index));
              const at=p.at(index);
              if(Math.abs(here()-at)>.25) move(at);
              // A search hit may be halfway down the leading column. Keep the
              // exact base-text offset through reflow, not just its column.
              if(requestedAnchor || restored) {
                p.anchor=requestedAnchor || anchor;
                p.quoteOffset=requestedAnchor ? requestedOffset : priorOffset;
              } else if(action!=='align' || p.index!==index || p.navigation!==navigation || !p.anchor) {
                p.anchor=p.remember(index);
                p.quoteOffset=null;
              }
              p.index=index;p.navigation=navigation;
              const first=Math.max(0,(p.cuts[index]-at)/w);
              const last=Math.min(1,((p.cuts[index+1]??(at+w))-at)/w);
              const fraction=at/Math.max(1,root.scrollWidth);
              return sign<0?[edge,1-last,1-first,index,p.cuts.length,fraction]:[edge,first,last,index,p.cuts.length,fraction];
            })()
        """.trimIndent()
    }
}
